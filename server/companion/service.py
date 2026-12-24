"""Start the household companion beside the actual bound trainer, with a shared shutdown."""
from contextlib import contextmanager
from http.server import ThreadingHTTPServer
import ssl
import subprocess
import sys
import threading
import time
from urllib.parse import urlsplit

from .companion_api import Companion, Handler
from .installation import tailnet_address, tls_context


class MobileServer(ThreadingHTTPServer):
    """Leave TLS handshakes to connection workers. Keep the accept loop responsive."""
    tls = None
    tailnet = None

    def process_request_thread(self, request, address):
        request.settimeout(30)
        if self.tls:
            try:
                request = self.tls.wrap_socket(request, server_side=True)
            except (OSError, ssl.SSLError):
                request.close()
                return
        super().process_request_thread(request, address)


def config_for(home, trainer_port):
    network = home.network
    host = urlsplit(network['url']).hostname if network['url'] else None
    base = f'127.0.0.1:{trainer_port}'
    modes = ['token']
    if network['mode'] == 'tailscale':
        modes.append('tailscale-serve')
    return {
        'listen': {'host': network['host'], 'port': network['port'], 'allowed_hosts': [host] if host else []},
        'backend': {'base': 'http://' + base, 'host_header': base, 'household': str(home.namespace)},
        'identity': {'modes': modes}, 'profiles': {}, 'state_dir': str(home.folder),
        'calendar': {'time_zone': home.home['timeZone']}
    }


class ExistingServe:
    """A read-only check of a persistent, operator-owned route. Never start or stop it."""
    def __init__(self, network):
        self.network = network
        self.lock = threading.Lock()
        self.checked_until = 0
        self.status = 1

    def poll(self):
        with self.lock:
            if time.monotonic() >= self.checked_until:
                try:
                    url = tailnet_address(self.network['httpsPort'], existing_port=self.network['port'])
                except (OSError, ValueError, AttributeError, TypeError):
                    url = None
                self.status = None if url and url == self.network['url'] else 1
                self.checked_until = time.monotonic() + 5
            return self.status


@contextmanager
def tailnet_proxy(network):
    """Foreground Serve is removed with this process. Never reset or replace other services."""
    if network['mode'] != 'tailscale':
        yield None
        return
    if network.get('existingServe'):
        route = ExistingServe(network)
        if route.poll() is not None:
            print('Existing private Tailscale route unavailable. Network logins disabled.', file=sys.stderr)
        yield route
        return
    process = None
    try:
        port = network['httpsPort']
        if tailnet_address(port) != network['url']:
            raise ValueError('The Tailscale host changed. Update the household address first.')
        target = f"http://127.0.0.1:{network['port']}"
        process = subprocess.Popen(['tailscale', 'serve', f'--https={port}', target], stdin=subprocess.DEVNULL)
    except (OSError, ValueError) as error:
        print(f'Tailscale unavailable. The trainer stays local. {error}', file=sys.stderr)
    if process is not None:
        def watch():
            process.wait()
            if not stopping.is_set():
                print('Tailscale Serve stopped. Check HTTPS permissions and restart to reconnect.', file=sys.stderr)

        stopping = threading.Event()
        threading.Thread(target=watch, name='homegym-serve', daemon=True).start()
    try:
        yield process
    finally:
        if process is not None:
            stopping.set()
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()


@contextmanager
def mobile_service(home, trainer_port):
    config = config_for(home, trainer_port)
    network = home.network
    if network['host'] != '127.0.0.1' and network['mode'] != 'tls':
        raise ValueError('The companion requires TLS off loopback')
    with MobileServer((network['host'], network['port']), Handler) as server:
        if network['mode'] == 'tls':
            server.tls = tls_context(network)
        server.companion = Companion(config, household=home)
        worker = threading.Thread(target=server.serve_forever, name='homegym-mobile', daemon=True)
        worker.start()
        try:
            with tailnet_proxy(network) as proxy:
                server.tailnet = proxy
                available = network['mode'] != 'tailscale' or (proxy is not None and proxy.poll() is None)
                address = network['url'] if available else None
                print('Home Gym companion listening on', server.server_address,
                      '·', address or 'loopback only', flush=True)
                yield
        finally:
            server.shutdown()
            worker.join()
