'use strict';

const $ = id => document.getElementById(id);
const element = (tag, className = '', ...children) => {
  const el = document.createElement(tag);
  if (className) el.className = className;
  el.append(...children);
  return el;
};
const svg = (tag, attrs) => {
  const el = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [k, v] of Object.entries(attrs)) el.setAttribute(k, v);
  return el;
};
function icon(name) {
  const image = svg('svg', {class: 'icon', 'aria-hidden': 'true'});
  image.append(svg('use', {href: '#' + name}));
  return image;
}
function button(label, click, cls = 'bare', graphic = '') {
  const b = element('button', cls);
  b.type = 'button';
  if (graphic) b.append(icon(graphic));
  b.append(label);
  b.onclick = click;
  return b;
}
function words(label, sub) {
  const block = element('div', 'words', element('strong', '', label));
  if (sub) block.append(element('small', '', sub));
  return block;
}
const disc = name => element('span', 'disc', icon(name));
const note = text => element('p', '', text);
const editor = $('editor'), modal = $('modal'), fields = $('fields'), buttons = $('buttons');
const colors = ['#22634D', '#A34C29', '#4C5B92', '#826337', '#3D7379', '#7D4059'];
let key = location.hash.slice(1), home, expireTimer, toastTimer, sending = false;
history.replaceState(null, '', '/');

function notice(message) {
  clearTimeout(toastTimer);
  $('notice').textContent = message;
  $('notice').hidden = false;
  toastTimer = setTimeout(() => $('notice').hidden = true, 4200);
}

function lock(message) {
  key = '';
  home = null;
  clearTimeout(expireTimer);
  modal.close();
  for (const id of ['people', 'devices', 'assignments', 'prize', 'connection', 'fields', 'buttons']) {
    $(id).replaceChildren();
  }
  $('household').hidden = $('session').hidden = $('notice').hidden = true;
  $('message').replaceChildren(element('h1', '', 'Settings locked'), note(message));
  $('message').hidden = false;
}

async function send(action, data = {}) {
  if (sending) return;
  if (!key) return lock('Open the private link from the server to manage this household.');
  sending = true;
  $('errors').hidden = true;
  const submit = editor.querySelector('[type=submit]');
  if (submit) submit.disabled = true;
  try {
    const res = await fetch('/manage', {
      method: 'POST', headers: {'Authorization': 'Bearer ' + key, 'Content-Type': 'application/json'},
      body: JSON.stringify({...data, action}), redirect: 'error', cache: 'no-store'
    });
    const answer = await res.json();
    if (res.status === 401) return lock(answer.error);
    if (!res.ok) throw new Error(answer.error || 'Could not save. Check the fields and try again.');
    if (action === 'lock') return lock('Run the dashboard command again to start a new session.');
    if (answer.session) key = answer.session;
    home = answer.state;
    clearTimeout(expireTimer);
    expireTimer = setTimeout(() => lock('Your session expired. Run the dashboard command again.'), 1800000);
    render();
    if (answer.token || answer.code) return showSecret(answer);
    modal.close();
    if (action !== 'open') notice(action === 'status' ? 'Household refreshed' : 'Changes saved');
  } catch (error) {
    const message = error instanceof TypeError ? 'Connection lost. Check the server before you retry.' : error.message;
    if (action === 'open' || action === 'lock') lock(message);
    else if (modal.open) {
      $('errors').textContent = message;
      $('errors').hidden = false;
    } else notice(message);
  } finally {
    if (submit) submit.disabled = false;
    sending = false;
  }
}

function avatar(person, index) {
  const image = svg('svg', {class: 'avatar', viewBox: '0 0 44 44', 'aria-hidden': 'true'});
  const color = /^#[0-9a-f]{6}$/i.test(person.color) ? person.color : colors[index % colors.length];
  const [r, g, b] = color.slice(1).match(/../g).map(hex => parseInt(hex, 16));
  const ink = (.299*r + .587*g + .114*b) > 142 ? '#142822' : '#fff';
  const text = svg('text', {x: 22, y: 28, fill: ink, 'text-anchor': 'middle'});
  text.textContent = Array.from(person.name.trim())[0].toUpperCase();
  image.append(svg('circle', {cx: 22, cy: 22, r: 21.5, fill: color, stroke: '#102f2420'}), text);
  return image;
}

function personRow(person, index) {
  const linked = home.access.filter(item => item.preferred === person.key);
  const edit = button('Edit', () => personForm(person), 'bare', 'edit');
  edit.setAttribute('aria-label', 'Edit ' + person.name);
  const detail = linked.length ? linked.map(a => a.login || a.name).join(', ') : 'No phone linked';
  return element('li', 'line', avatar(person, index), words(person.name, detail), edit);
}

function deviceRow(grant) {
  const bike = grant.kind === 'bike';
  const describe = grant.reads.map(key => {
    const name = home.people.find(p => p.key === key)?.name || 'Removed person';
    if (bike) return name;
    return name + (grant.writes.includes(key) ? ' · edit' : ' · view');
  });
  const label = grant.login || grant.name;
  const manage = button('Manage', () => accessForm(grant.kind, grant));
  manage.setAttribute('aria-label', 'Manage ' + label);
  return element('li', 'line', disc(grant.kind === 'tailscale' ? 'login' : grant.kind),
    words(label, (bike ? 'Ride sync for ' : '') + describe.join(', ')), manage);
}

function render() {
  $('message').hidden = true;
  $('session').hidden = $('household').hidden = false;
  $('people-count').textContent = home.people.length;
  $('people').replaceChildren(...home.people.map(personRow));
  $('device-count').textContent = home.access.length;
  $('devices').replaceChildren(...home.access.map(deviceRow));
  if (home.pairing) {
    const until = new Date(home.pairing.expires * 1000).toLocaleTimeString([], {hour:'numeric', minute:'2-digit'});
    $('devices').append(element('li', 'line', disc('bike'),
      words(home.pairing.label, 'Waiting for the bike until ' + until),
      button('Cancel code', () => send('cancel'))));
  } else if (!home.access.length) {
    $('devices').append(element('li', 'line', disc('phone'),
      words('No devices yet', 'Link a phone or bike to start syncing.'), button('Connect', chooseDevice)));
  }
  $('assignments').replaceChildren(...['bike', 'tonal'].map(machine => {
    const slots = machine + 'Slot';
    const names = home.people.filter(p => p[slots] != null).sort((a,b) => a[slots] - b[slots]).map(p => p.name);
    return element('div', 'machine', icon(machine), element('b', '', machine === 'bike' ? 'Bike' : 'Trainer'),
      element('span', names.length ? '' : 'empty', names.join(', ') || 'Unassigned'));
  }));
  const {monthlyDollars, prizeStartMonth} = home.competition;
  const prize = monthlyDollars ? '$' + monthlyDollars.toLocaleString() + ' per month from ' + prizeStartMonth :
    'No monthly prize set';
  $('prize').replaceChildren(disc('trophy'), words('Bike competition', prize), button('Edit', prizeForm));
  const connection = element('div', 'inline', disc('server'), words('Gym address', home.url || 'Local access only'));
  if (home.url) connection.append(copyButton(home.url));
  $('connection').replaceChildren(connection);
  $('connection').append(note(home.timeZone.replaceAll('_', ' ') + '  ·  ' +
    (home.trainer ? 'Trainer configured' : 'No trainer configured')));
  if (!home.url) $('connection').append(note('Use the network command on the server to set up HTTPS for phones and bikes.'));
}

function show(title, submitLabel, onSave) {
  $('dialog-title').textContent = title;
  $('errors').hidden = true;
  fields.replaceChildren();
  buttons.replaceChildren();
  editor.onsubmit = event => {
    event.preventDefault();
    if (!sending) onSave?.();
  };
  if (submitLabel) {
    const save = button(submitLabel, null, 'primary');
    save.type = 'submit';
    buttons.append(button('Cancel', () => modal.close()), save);
  }
  if (!modal.open) modal.showModal();
  modal.scrollTop = 0;
  requestAnimationFrame(() => (fields.querySelector('input, select, button') || $('dismiss')).focus());
}
function input(type, value = '') {
  const el = element('input');
  el.type = type;
  el.required = true;
  el.value = value;
  el.maxLength = 64;
  return el;
}
function select(options, value) {
  const el = element('select');
  for (const [key, name] of options) el.append(new Option(name, key));
  if (value != null) el.value = value;
  return el;
}
const label = (name, field) => element('label', '', name, field);
const people = () => home.people.map(p => [p.key, p.name]);
const pair = (...controls) => element('div', 'pair', ...controls);
function personForm(person = null) {
  const name = input('text', person?.name);
  name.placeholder = 'Full name or nickname';
  const index = person ? home.people.indexOf(person) : home.people.length;
  const color = input('color', person?.color || colors[index % colors.length]);
  show(person ? 'Edit person' : 'Add person', person ? 'Save changes' : 'Add person', () =>
    send(person ? 'edit' : 'add', {person: person?.key, name: name.value.trim(), color: color.value}));
  fields.append(element('div', 'pair profile', label('Display name', name), label('Color', color)),
    note(person ? 'Changing a name keeps the same workout history, access and Watch assignments.' :
      'This creates a private profile. Connect a device to give it access to this person.'));
}

function watchForm() {
  const values = {};
  show('Watch auto-start', 'Save assignments', () => {
    const slots = machine => values[machine].map(el => el.value || null);
    send('slots', {bike: slots('bike'), tonal: slots('tonal')});
  });
  fields.append(note('Each slot lets one person’s Apple Watch recognize a Bluetooth workout signal.'));
  for (const [machine, title] of [['bike', 'Bike'], ['tonal', 'Trainer']]) {
    const options = [['', 'Unassigned'], ...people()];
    values[machine] = [0, 1].map(slot => select(options, home.people.find(p => p[machine + 'Slot'] === slot)?.key));
    fields.append(pair(...values[machine].map((el, index) => label(title + (index ? ' · second' : ' · first'), el))));
  }
  fields.append(note('For lifts without a trainer slot, keep Home Gym open on the iPhone so it can check the server. Turn off automatic starts in the phone’s Apple Watch settings if needed.'),
    note('After changing slots, refresh the machines and the phones before the next workout.'));
}

function prizeForm() {
  const amount = input('number', home.competition.monthlyDollars);
  amount.min = 0;
  amount.max = 1000000;
  const since = input('month', home.competition.prizeStartMonth || '');
  since.required = false;
  since.placeholder = 'YYYY-MM';
  amount.oninput = () => since.required = amount.valueAsNumber > 0;
  amount.oninput();
  show('Bike competition', 'Save prize', () =>
    send('competition', {dollars: amount.valueAsNumber, month: amount.valueAsNumber ? since.value : null}));
  const names = home.people.filter(p => home.competition.participants.includes(p.key)).map(p => p.name);
  fields.append(note(names.length > 1 ? 'Competing riders include ' + names.join(', ') + '.' :
      'Pair a bike with at least two riders to run a competition.'),
    pair(label('Amount in USD', amount), label('First month', since)),
    note('Enter zero to turn prizes off. Changes also apply to past months. No money changes hands.'),
    note('A phone shows prizes only when its visible profiles match the bike riders. Check Device access to change who can see each profile.'),
    note('If two devices show different points, update both apps. Each works out the points itself.'));
}

function chooseDevice() {
  show('Connect a device');
  const choices = [['phone', 'iPhone', 'Create a personal access token.'],
    ['bike', 'Bike', 'Choose riders and get a pairing code.']];
  if (home.mode === 'tailscale') choices.push(['login', 'Tailscale login', 'Allow a phone to use its network identity.']);
  for (const [kind, title, subtitle] of choices) {
    const b = button('', () => accessForm(kind), 'choose-device');
    b.append(disc(kind), words(title, subtitle), icon('next'));
    fields.append(b);
  }
}

function accessForm(kind, grant = null) {
  const bike = kind === 'bike', network = kind === 'login' || kind === 'tailscale';
  const owner = select(people(), grant?.preferred);
  const name = input(network ? 'email' : 'text', bike ? 'Home bike' : '');
  name.placeholder = network ? 'name@example.org' : 'Personal iPhone';
  if (network) name.maxLength = 254;
  const permitted = new Map();
  const submit = grant ? 'Save access' : bike ? 'Get code' : network ? 'Allow login' : 'Create token';
  const title = grant ? 'Manage access' : bike ? 'Pair a bike' : network ? 'Allow a login' : 'Connect an iPhone';
  show(title, submit, () => {
    const read = [], write = [];
    for (const [key, field] of permitted) {
      if (bike ? field.checked : field.value !== 'none') read.push(key);
      if (!bike && field.value === 'edit') write.push(key);
    }
    if (grant) return send('permissions', {id: grant.id, read, write});
    const device = name.value.trim();
    send(kind, {owner: owner.value, read, write, label: network ? null : device,
      login: network ? device : null, readOnly: !bike && !write.includes(owner.value)});
  });
  if (grant) {
    fields.append(element('div', 'inline', disc(network ? 'login' : kind), words(grant.login || grant.name,
      bike ? 'Rides only' : !grant.preferred ? 'No owner' :
        'Owner · ' + (home.people.find(p => p.key === grant.preferred)?.name || 'Removed person'))));
    buttons.prepend(button('Revoke', () => revoke(grant), 'remove'));
  } else {
    fields.append(label(network ? 'Tailscale login' : 'Device name', name));
    if (!bike) fields.append(label('Owner', owner));
  }
  if (bike) {
    fields.append(note('Only selected riders can sync rides. The bike cannot read strength workouts.'));
    if (home.pairing && !grant) fields.append(note('A new code cancels the previous code.'));
  } else {
    fields.append(note('Allow a person’s history to be viewed, or let this device edit their workouts too.'));
  }
  const list = element('div');
  fields.append(list);
  function options() {
    permitted.clear();
    list.replaceChildren();
    for (const person of home.people) {
      const key = person.key;
      let field;
      if (bike) {
        field = input('checkbox');
        field.required = false;
        field.checked = grant?.reads.includes(key) ?? false;
      } else {
        // A key for a tool can have no owner.
        const primary = key === (grant ? grant.preferred : owner.value);
        const access = [['view', 'View'], ['edit', 'Edit']];
        if (!primary) access.unshift(['none', 'Private']);
        const initial = grant ? grant.writes.includes(key) ? 'edit' : grant.reads.includes(key) ? 'view' : 'none'
          : primary ? 'edit' : 'none';
        field = select(access, initial);
      }
      permitted.set(key, field);
      const personName = element('span', '', person.name);
      list.append(element('label', 'choice', ...(bike ? [field, personName] : [personName, field])));
    }
    if (!bike && !grant) {
      const limit = () => {
        const readOnly = permitted.get(owner.value)?.value === 'view';
        for (const [key, el] of permitted) {
          if (key === owner.value) continue;
          if (readOnly && el.value === 'edit') el.value = 'view';
          el.querySelector('[value=edit]').disabled = readOnly;
        }
      };
      permitted.get(owner.value)?.addEventListener('change', limit);
      limit();
    }
  }
  owner.onchange = options;
  options();
}

function revoke(grant) {
  show('Revoke access?', 'Revoke access', () => send('revoke', {id: grant.id}));
  fields.append(note((grant.login || grant.name) + ' will lose access to the server immediately. Existing workouts stay saved.'));
  buttons.lastElementChild.className = 'danger';
}

function copyButton(text) {
  const copy = button('Copy', async () => {
    try {
      await navigator.clipboard.writeText(text);
      copy.textContent = 'Copied';
      setTimeout(() => copy.replaceChildren(icon('copy'), 'Copy'), 1800);
    } catch {
      copy.textContent = 'Select text to copy';
    }
  }, 'bare', 'copy');
  return copy;
}

function showSecret({code, token}) {
  const output = (text, cls = '') => element('div', 'output', element('code', cls, text), copyButton(text));
  show(code ? 'Pairing code' : 'Phone access token');
  if (home.url) fields.append(output(home.url));
  else fields.append(note('Set up HTTPS on the server before connecting the device.'));
  if (code) {
    fields.append(note('On the bike, open Connect Home Gym. Enter the gym address and this code within 10 minutes.'),
      output(code, 'code'), note('Select a rider for each profile on the bike, then refresh this page to check access.'));
  } else {
    fields.append(note('On the iPhone, choose Connect your gym and enter the gym address. Turn on Use an access token and paste this value.'),
      output(token), note('This is the only time the token is shown. Treat it as a password.'));
  }
  buttons.append(button('Done', () => modal.close(), 'primary'));
}

modal.onclose = () => {
  editor.onsubmit = null;
  fields.replaceChildren();
  buttons.replaceChildren();
};
modal.oncancel = e => { if (sending) e.preventDefault(); };
$('dismiss').onclick = () => { if (!sending) modal.close(); };
$('add').onclick = () => personForm();
$('connect').onclick = chooseDevice;
$('assign').onclick = watchForm;
$('refresh').onclick = () => send('status');
$('end').onclick = () => send('lock');
window.addEventListener('pagehide', () => lock('Run the dashboard command again to start a new session.'));
send('open');
