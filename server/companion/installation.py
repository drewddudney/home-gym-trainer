"""Network setup for one household. Only the companion can be published."""
import argparse
import ipaddress
import json
from pathlib import Path
import re
import ssl
import subprocess
from urllib.parse import urlsplit

from gym import household

CONFIG = 'companion.json'
SCHEMA = 'homegym-server/1'
NO_PHONES = 'This home has no access for phones and bikes yet. Stop the server and run setup_server.py with --upgrade.'


def port(value):
    number = int(value)
    if not 1 <= number <= 65535:
        raise argparse.ArgumentTypeError('use a port between 1 and 65535')
    return number


def options(parser):
    network = parser.add_argument_group('Phone and bike access')
    mode = network.add_mutually_exclusive_group()
    mode.add_argument('--tailscale', action='store_true',
                      help='use a dedicated private Tailscale Serve HTTPS port on this signed-in computer')
    mode.add_argument('--existing-serve', action='store_true',
                      help='verify and reuse an existing private Tailscale Serve root without changing it')
    mode.add_argument('--url', help='HTTPS address on your own reverse proxy, including any path prefix')
    network.add_argument('--companion-port', type=port, default=8750, help='companion port (default 8750)')
    network.add_argument('--https-port', type=port, help='private Tailscale HTTPS port (default 8443)')
    network.add_argument('--bind', help='private IPv4 address for direct HTTPS, requires --url --cert --key')
    network.add_argument('--cert', help='PEM certificate chain for direct HTTPS')
    network.add_argument('--key', help='private key file for direct HTTPS')


def connect_trainer(data, serial):
    """Attach the first trainer to a household that began without one, with the server stopped."""
    settings = household.load(data)
    if settings['trainerSerial'] not in (None, serial):
        raise ValueError('A trainer is already assigned to this home')
    household.save(data, dict(settings, trainerSerial=household.trainer_serial(serial)))


def https_address(value):
    if any(ord(c) <= 32 or ord(c) >= 127 for c in value) or any(c in value for c in '?#@\\'):
        raise ValueError('Enter a plain HTTPS address with an optional path')
    url = urlsplit(value)
    if (url.scheme != 'https' or not url.hostname or url.port == 0 or
            not re.fullmatch(r'[a-zA-Z0-9.-]+(?::[0-9]{1,5})?', url.netloc) or
            any(not re.fullmatch(r'[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?', part)
                for part in url.hostname.split('.')) or
            not re.fullmatch(r'(?:/[a-zA-Z0-9_~-][a-zA-Z0-9._~-]*)*/?', url.path)):
        raise ValueError('Enter an HTTPS address such as https://gym.example.org')
    return value.rstrip('/')


def tailnet(*args):
    try:
        result = subprocess.run(['tailscale', *args, '--json'], capture_output=True, timeout=10, check=True)
        info = json.loads(result.stdout) or {}
        if not isinstance(info, dict):
            raise ValueError('Unexpected Tailscale response')
        return info
    except (OSError, subprocess.SubprocessError, ValueError) as exc:
        raise ValueError('Start Tailscale and sign in on the server before using --tailscale') from exc


def _in_use(config, port):
    """A foreground Serve session can own a port even when the persistent config is empty."""
    suffix = ':' + str(port)
    if not isinstance(config, dict):
        raise ValueError('Could not check Tailscale port ownership')
    if str(port) in (config.get('TCP') or {}):
        return True
    for section in ('Web', 'AllowFunnel'):
        if any(key.endswith(suffix) for key in (config.get(section) or {})):
            return True
    return any(_in_use(session, port) for session in (config.get('Foreground') or {}).values())


def tailnet_address(https_port, *, existing_port=None):
    info = tailnet('status')
    host = (info.get('Self') or {}).get('DNSName', '').rstrip('.')
    if info.get('BackendState') != 'Running' or not host:
        raise ValueError('A running Tailscale connection with a DNS name is required')
    config = tailnet('serve', 'status')
    if existing_port is not None:
        endpoint = f'{host}:{https_port}'
        tcp = (config.get('TCP') or {}).get(str(https_port)) or {}
        route = ((config.get('Web') or {}).get(endpoint) or {}).get('Handlers') or {}
        target = (route.get('/') or {}).get('Proxy')
        if (tcp.get('HTTPS') is not True or (config.get('AllowFunnel') or {}).get(endpoint)
                or target not in (f'http://127.0.0.1:{existing_port}', f'http://localhost:{existing_port}')
                or any(_in_use(s, https_port) for s in (config.get('Foreground') or {}).values())):
            raise ValueError('Expected a private HTTPS Serve root pointing to this loopback companion port')
    elif _in_use(config, https_port):
        raise ValueError(f'Tailscale port {https_port} is already configured. Pick a free --https-port.')
    return https_address('https://' + host + (f':{https_port}' if https_port != 443 else ''))


def tls_context(network):
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.minimum_version = ssl.TLSVersion.TLSv1_2
    tls.load_cert_chain(network['cert'], network['key'], password=b'')
    return tls


def network_options(args, trainer_port):
    if args.companion_port == trainer_port:
        raise ValueError('Give the companion and the trainer different ports')
    if args.https_port and not (args.tailscale or args.existing_serve):
        raise ValueError('--https-port belongs to --tailscale or --existing-serve')
    settings = {'host': '127.0.0.1', 'port': args.companion_port, 'url': None, 'mode': 'local'}
    if args.url:
        settings.update(url=https_address(args.url), mode='proxy')
    if args.bind or args.cert or args.key:
        if not (args.url and args.bind and args.cert and args.key):
            raise ValueError('Direct HTTPS needs --bind, --url, --cert and --key together')
        host = ipaddress.IPv4Address(args.bind)
        if not host.is_private or host.is_unspecified or host.is_multicast or host.is_reserved:
            raise ValueError('Bind direct HTTPS to a private IPv4 address')
        parsed = urlsplit(settings['url'])
        if parsed.path or (parsed.port or 443) != args.companion_port:
            raise ValueError('For direct HTTPS, --url must have the companion port and no path')
        settings.update(mode='tls', host=str(host), cert=str(Path(args.cert).expanduser().resolve(strict=True)),
                        key=str(Path(args.key).expanduser().resolve(strict=True)))
        tls_context(settings)
    if args.tailscale or args.existing_serve:
        external = args.https_port or (443 if args.existing_serve else 8443)
        if external in (trainer_port, args.companion_port):
            raise ValueError('Choose a separate --https-port for Tailscale')
        if args.existing_serve:
            address = tailnet_address(external, existing_port=args.companion_port)
            settings.update(mode='tailscale', url=address, httpsPort=external, existingServe=True)
        else:
            settings.update(mode='tailscale', url=tailnet_address(external), httpsPort=external)
    return settings


def validate_data(data):
    if data.is_relative_to(Path(__file__).resolve().parents[1]):
        raise ValueError('Use a private household data folder outside this checkout')
    if (data / CONFIG).exists():
        raise ValueError('Phone access is installed here already. Use manage_gym.py to make changes.')


def install(data, network):
    """Adds the phone service. Never changes the household, its people or their access."""
    validate_data(data)
    settings = household.load(data)
    if data.stat().st_mode & 0o077 or (data / 'private').stat().st_mode & 0o077:
        raise ValueError('The household folder and its private subfolder must have permissions 700')
    household.write_private(data / CONFIG, {'schema': SCHEMA, 'householdId': settings['householdId'], 'network': network})


def load(data):
    """(companion.json, household.json). A home without phone access has the network mode "none"."""
    settings = household.load(data)
    if not (data / CONFIG).exists():
        return {'network': {'mode': 'none', 'url': None}}, settings
    config = json.loads((data / CONFIG).read_bytes())
    if config.get('schema') != SCHEMA or config['householdId'] != settings['householdId']:
        raise ValueError('These settings belong to a different household')
    return config, settings


def reconfigure(data, args):
    config, settings = load(data)
    if config['network']['mode'] == 'none':
        raise ValueError(NO_PHONES)
    config['network'] = network_options(args, settings['port'])
    household.write_private(data / CONFIG, config)
    return config['network']['url']
