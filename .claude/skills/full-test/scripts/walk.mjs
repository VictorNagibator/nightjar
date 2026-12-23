// Walks through Nightjar in a real browser the way its users do, on the stand that
// e2e.sh starts: from registration to an outage, its alerts, the recovery and deletion.
//
//   e2e.sh walk [--out DIR] [--headed]
//
// Writes DIR/report.md, DIR/report.json and a screenshot per stage (DIR defaults to a new
// folder under the system's temporary directory). Exits with 1 if anything failed.
//
// A stage that fails does not stop the walk: later stages run unless they need it. To
// cover a new feature, add a stage where a user would meet it.
import { createHmac } from 'node:crypto';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { parseArgs } from 'node:util';

const { chromium, expect } = (() => {
	const require = createRequire(join(process.env.PLAYWRIGHT_HOME, 'index.js'));
	return { ...require('playwright'), ...require('playwright/test') };
})();

const { values: args } = parseArgs({ options: { out: { type: 'string' }, headed: { type: 'boolean' } } });
const out = args.out ?? mkdtempSync(join(tmpdir(), 'nightjar-walk-'));
mkdirSync(out, { recursive: true });

const base = 'http://localhost:18080';
const mailpit = 'http://localhost:18025';
const target = 'http://localhost:19000';
// As the containers see the target.
const site = 'http://target:9000/site';
const hook = 'http://target:9000/hook';

const run = Date.now().toString(36);
const user = { email: `walk-${run}@example.com`, password: 'a long passphrase' };
const slug = `walk-${run}`;

// ---------------------------------------------------------------- the walk's machinery

const stages = [];
// Problems nobody asserted: script errors, CSP violations, answers with 5xx.
const pageProblems = [];
let current = 'before the first stage';
// The page that the current stage opened beside the owner's, if any.
let opened;

const browser = await chromium.launch({ headless: !args.headed });

async function open(options = {}) {
	// Not UTC, so that a wrong time zone shows.
	const context = await browser.newContext({ baseURL: base, timezoneId: 'Asia/Novosibirsk',
		viewport: { width: 1280, height: 900 }, ...options });
	const page = await context.newPage();
	opened = page;
	const problem = (text) => pageProblems.push({ stage: current, url: page.url(), text });
	page.on('pageerror', (error) => problem(`script error: ${error.message}`));
	page.on('console', (message) => {
		// Rejected requests (4xx) are logged too; stages check those through the page.
		if (message.type() === 'error' && !/status of 4|^Response Status Error Code 4/.test(message.text())) {
			problem(`console: ${message.text()}`);
		}
	});
	page.on('response', (response) => {
		if (response.status() >= 500) {
			problem(`${response.status()} from ${response.request().method()} ${response.url()}`);
		}
	});
	// hx-confirm asks with a native dialog.
	page.on('dialog', (dialog) => dialog.accept());
	return page;
}

let page = await open();

async function stage(name, needs, steps) {
	const missing = needs.filter((need) => stages.find((done) => done.name === need)?.result !== 'passed');
	const number = String(stages.length + 1).padStart(2, '0');
	if (missing.length) {
		stages.push({ name, result: 'skipped', detail: `needs: ${missing.join(', ')}` });
		console.log(`skip ${number} ${name} (needs: ${missing.join(', ')})`);
		return;
	}
	current = name;
	const started = Date.now();
	const entry = { name, result: 'passed', screenshot: `${number}-${name.replace(/\W+/g, '-')}.png` };
	// Some stages look at another page (a visitor, a phone): that is the one to shoot, also on failure.
	opened = undefined;
	try {
		await steps();
	}
	catch (error) {
		entry.result = 'failed';
		// Playwright colours its messages.
		entry.detail = error.message.replace(/\x1b\[\d+m/g, '').trim();
	}
	const shown = opened ?? page;
	await shown.screenshot({ path: join(out, entry.screenshot), fullPage: true }).catch(() => {});
	if (shown !== page) {
		await shown.context().close();
	}
	entry.seconds = Math.round((Date.now() - started) / 1000);
	stages.push(entry);
	console.log(`${entry.result === 'passed' ? 'ok  ' : 'FAIL'} ${number} ${name} (${entry.seconds} s)`
		+ (entry.detail ? `\n     ${entry.detail.split('\n').slice(0, 6).join('\n     ')}` : ''));
}

const button = (name, root = page) => root.getByRole('button', { name, exact: true });
const link = (name, root = page) => root.getByRole('link', { name, exact: true });
/** Follows a link and waits for the scripts: a form sent before htmx is ready goes out as a plain GET. */
const follow = async (name, root = page) => {
	await link(name, root).click();
	await root.waitForLoadState('load');
};
/** Waits for the page that a button reloads, known by something only the new one shows, and for its scripts. */
const reloaded = async (sign) => {
	await expect(sign).toBeVisible();
	await page.waitForLoadState('load');
};
const heading = (name, root = page) => root.getByRole('heading', { name, exact: true });

async function poll(what, seconds, probe) {
	const deadline = Date.now() + seconds * 1000;
	for (;;) {
		const found = await probe();
		if (found) {
			return found;
		}
		if (Date.now() > deadline) {
			throw new Error(`Waited ${seconds} s for ${what}`);
		}
		await new Promise((resolve) => setTimeout(resolve, 2000));
	}
}

const json = async (url, options) => (await fetch(url, options)).json();

/** The text of the newest email to the user whose subject matches. */
const mail = (subject) => poll(`an email about ${subject}`, 60, async () => {
	const found = await json(`${mailpit}/api/v1/search?query=${encodeURIComponent(`to:${user.email}`)}`);
	const message = found.messages.find((candidate) => subject.test(candidate.Subject));
	return message && (await json(`${mailpit}/api/v1/message/${message.ID}`)).Text;
});
const linkIn = (text) => text.match(/https?:\/\/\S+token=[\w-]+/)[0];

/**
 * A webhook of this run, checked as docs/alerts.md tells receivers to. Alerts must be about
 * the shop: the monitor of a private address goes down as well, at a time of its own.
 */
const webhook = (event) => poll(`the webhook ${event}`, 60, async () => {
	const received = (await json(`${target}/hooks`)).filter((one) => one.headers['x-nightjar-event'] === event
		&& one.headers['x-nightjar-signature'] === 'sha256=' + createHmac('sha256', user.webhookSecret)
			.update(`${one.headers['x-nightjar-timestamp']}.${one.body}`).digest('hex'));
	return received.map((one) => JSON.parse(one.body))
		.findLast((body) => event === 'test' || body.monitor.url === site);
});

/** The code that an authenticator app shows for the key (RFC 6238). */
const totp = (key) => {
	const bits = [...key.replace(/\s/g, '')]
		.map((char) => 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'.indexOf(char).toString(2).padStart(5, '0')).join('');
	const secret = Buffer.from(bits.match(/.{8}/g).map((byte) => parseInt(byte, 2)));
	const step = Buffer.alloc(8);
	step.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30_000)));
	const hash = createHmac('sha1', secret).update(step).digest();
	return String((hash.readUInt32BE(hash.at(-1) & 15) & 0x7fffffff) % 1_000_000).padStart(6, '0');
};

const breakSite = (up) => fetch(`${target}/control?up=${up}`, { method: 'POST' });

/** Reloads the monitor's page until its status is the given one. */
const status = (label, seconds) => poll(`the status ${label}`, seconds, async () => {
	await page.goto(user.monitor);
	return (await page.locator('.page-head .status').textContent()).trim() === label;
});

async function signIn(where, password = user.password) {
	await where.goto('/login');
	await where.getByLabel('Email').fill(user.email);
	await where.getByLabel('Password').fill(password);
	await button('Sign in', where).click();
}

async function addMonitor(name, url, options = async () => {}) {
	await page.goto('/');
	await page.getByLabel('Name').fill(name);
	await page.getByLabel('URL').fill(url);
	await options();
	await button('Add monitor').click();
	await page.waitForURL('**/monitors/*');
	return page.url();
}

// ---------------------------------------------------------------- an account

await breakSite(true);

await stage('visitor', [], async () => {
	await page.goto('/');
	await expect(page).toHaveURL(/\/login$/);
	await page.getByLabel('Email').fill(`nobody-${run}@example.com`);
	await page.getByLabel('Password').fill('not the password');
	await button('Sign in').click();
	// Also proves that htmx sent the CSRF header: without it the answer is a 403.
	await expect(page.locator('#login-alert')).toContainText('Invalid email or password');
	expect((await page.request.get('/status/no-such-page')).status()).toBe(404);
});

await stage('register', [], async () => {
	await page.goto('/register');
	await page.getByLabel('Email').fill(user.email);
	await page.getByLabel('Password').fill(user.password);
	await button('Create account').click();
	await page.waitForURL('**/login?confirm');
	await expect(page.getByText('we sent you an email')).toBeVisible();
});

await stage('no sign-in before the email is confirmed', ['register'], async () => {
	await signIn(page);
	await expect(page.locator('#login-alert')).not.toBeEmpty();
	await expect(page).toHaveURL(/\/login$/);
});

await stage('confirm the email', ['register'], async () => {
	const url = linkIn(await mail(/confirm/i));
	await page.goto(url);
	await button('Confirm').click();
	await page.waitForURL('**/login?verified');
	// The link works once.
	await page.goto(url);
	await button('Confirm').click();
	await expect(page.getByRole('alert')).toContainText('expired or was already used');
});

await stage('sign in', ['confirm the email'], async () => {
	await signIn(page);
	await page.waitForURL(`${base}/`);
	await expect(page.getByText('No monitors yet')).toBeVisible();
});

// ---------------------------------------------------------------- monitors

await stage('add a monitor', ['sign in'], async () => {
	await page.getByLabel('Name').fill('Shop');
	await page.getByLabel('URL').fill('ftp://example.com/');
	await button('Add monitor').click();
	await expect(page.locator('.field-error')).toContainText('URL:');

	user.monitor = await addMonitor('Shop', site, async () => {
		await page.getByText('More options').click();
		await page.getByLabel('Response contains').fill('Welcome');
	});
	await expect(heading('Shop')).toBeVisible();
	await expect(page.getByLabel('Response contains')).toHaveValue('Welcome');
});

await stage('first check', ['add a monitor'], async () => {
	await status('Up', 60);
	await expect(page.getByRole('row', { name: /OK 200/ })).toBeVisible();
	await expect(page.getByText('No incidents.')).toBeVisible();
});

await stage('statistics', ['first check'], async () => {
	await expect(page.getByText('Uptime by hour')).toBeVisible();
	for (const range of ['7d', '30d']) {
		await page.locator('.range button', { hasText: range }).click();
		await expect(page.locator('.range [aria-pressed=true]')).toHaveText(range);
	}
	await expect(page.getByText('Uptime by day')).toBeVisible();
	// Chart.js takes the canvas over shortly after htmx has put it in the page.
	await page.waitForFunction(() => Chart.getChart(document.querySelector('canvas[data-latency-chart]')),
		null, { timeout: 5000 });
});

await stage('pause, resume and edit', ['first check'], async () => {
	await button('Pause').click();
	await reloaded(button('Resume'));
	await button('Resume').click();
	await reloaded(button('Pause'));
	await page.getByLabel('Name').fill('Web shop');
	await button('Save').click();
	await expect(heading('Web shop')).toBeVisible();
});

await stage('private addresses are refused', ['sign in'], async () => {
	// The cloud metadata service: the classic target of SSRF.
	const url = await addMonitor('Inside', 'http://169.254.169.254/latest/meta-data/');
	await poll('the check to be refused', 60, async () => {
		await page.goto(url);
		// The panel loads after the page.
		return page.getByText('private or reserved address').first()
			.waitFor({ timeout: 3000 }).then(() => true, () => false);
	});
});

// ---------------------------------------------------------------- alerts, status page

await stage('turn alerts on', ['sign in'], async () => {
	await follow('Alerts');
	await button('Turn on').click();
	await expect(button('Turn off')).toBeVisible();
	await page.getByLabel('Address').fill(hook);
	await button('Add webhook').click();
	await expect(page.getByText('Saved.')).toBeVisible();
	user.webhookSecret = await page.getByLabel('Webhook secret').inputValue();
	await button('Send test event').click();
	await expect(page.getByText('Test event delivered')).toBeVisible();
	await webhook('test');
});

await stage('publish a status page', ['add a monitor', 'private addresses are refused'], async () => {
	await follow('Status pages');
	await page.getByLabel('Title').fill('Acme status');
	await page.getByLabel('Address').fill(slug);
	await button('Create page').click();
	await page.waitForURL('**/status-pages/*');
	const names = page.locator('tbody label.plain:not(.inline)');
	const [first, second] = await names.allTextContents();
	await page.getByLabel(first, { exact: true }).check();
	await page.getByLabel(second, { exact: true }).check();
	await page.getByLabel(`Move ${second} up`).click();
	await button('Save').click();
	await page.waitForURL('**/status-pages/*?saved');
	await expect(names).toHaveText([second, first]);
	user.statusPage = page.url();

	const visitor = await open();
	const answer = await visitor.goto(`/status/${slug}`);
	await expect(visitor.locator('.service h2')).toHaveText([second, first]);
	// Addresses are the owner's secret until they choose to show them.
	expect(await visitor.content()).not.toContain('169.254');
	// Cacheable by anyone, so the page itself must not set a cookie.
	expect(await answer.headerValue('set-cookie')).toBeNull();
	expect(await answer.headerValue('cache-control')).toContain('public');
});

// ---------------------------------------------------------------- an outage

await stage('the site goes down', ['first check', 'turn alerts on'], async () => {
	await breakSite(false);
	// Up to a minute until the next check, then two more 15 seconds apart.
	await status('Down', 150);
	await expect(page.getByText('Ongoing')).toBeVisible();
	await expect(page.getByText('Unexpected HTTP status 503').first()).toBeVisible();
	expect((await webhook('monitor.down')).cause).toContain('503');
	await mail(/shop is down/i);
});

await stage('write an update on the incident', ['the site goes down'], async () => {
	await follow('Write an update');
	await expect(heading('Incident')).toBeVisible();
	await page.getByLabel('Update').fill('   ');
	await button('Publish').click();
	await expect(page.getByRole('alert')).toBeVisible();
	await page.getByLabel('Update').fill('We found the cause.');
	await button('Publish').click();
	await expect(page.locator('.note-text')).toHaveText('We found the cause.');
});

await stage('visitors see the outage', ['the site goes down', 'publish a status page'], async () => {
	const visitor = await open();
	// The public page is cached for a minute.
	await poll('the outage on the status page', 90, async () => {
		await visitor.goto(`/status/${slug}`);
		// Not the banner: the monitor of a private address is down all along.
		const shop = visitor.locator('.service').filter({ has: visitor.getByRole('heading', { name: /shop/i }) });
		return (await shop.locator('.status').textContent()).trim() === 'Down';
	});
});

await stage('visitors read the update', ['write an update on the incident', 'publish a status page'], async () => {
	const visitor = await open();
	await poll('the update on the status page', 90, async () => {
		await visitor.goto(`/status/${slug}`);
		return await visitor.getByText('We found the cause.').count() > 0;
	});
	// The cause is for the owner only.
	await expect(visitor.locator('#board')).not.toContainText('503');
});

await stage('the site recovers', ['the site goes down'], async () => {
	await breakSite(true);
	await status('Up', 90);
	await expect(page.getByText('Recovered')).toBeVisible();
	expect((await webhook('monitor.recovered')).downtimeSeconds).toBeGreaterThan(0);
	await mail(/shop is up again/i);
});

// Also when the outage went wrong: the stages below need a working site.
await breakSite(true);

await stage('maintenance', ['first check'], async () => {
	await follow('Maintenance');
	await page.getByLabel('Title').fill('Database upgrade');
	// The form takes the account's zone, the one this browser reported on registration.
	const end = new Date(Date.now() + 3600_000);
	await page.getByLabel('Ends').fill(end.toLocaleString('sv', { timeZone: 'Asia/Novosibirsk' }).slice(0, 16)
		.replace(' ', 'T'));
	await button('Plan').click();
	await expect(page.getByRole('alert')).toBeVisible();
	await page.getByRole('checkbox', { name: /shop/i }).check();
	await button('Plan').click();
	await expect(page.getByRole('row', { name: /Running/ })).toBeVisible();
	await page.goto(user.monitor);
	await expect(page.locator('.page-head .status')).toHaveText('Maintenance');
	await follow('maintenance');
	await button('End now').click();
	await expect(page.getByRole('row', { name: /Over|Running/ })).not.toContainText('Running');
	await status('Up', 60);
});

// ---------------------------------------------------------------- on a phone

await stage('fits a phone', ['sign in'], async () => {
	const phone = await open({ viewport: { width: 375, height: 740 },
		storageState: await page.context().storageState() });
	const tooWide = [];
	const pages = ['/login', '/', '/maintenance', '/status-pages', '/settings', '/account', user.monitor,
		user.statusPage, `/status/${slug}`];
	for (const [i, path] of pages.filter(Boolean).entries()) {
		await phone.goto(path);
		await phone.waitForLoadState('networkidle');
		await phone.screenshot({ path: join(out, `phone-${i + 1}.png`), fullPage: true });
		const overflow = await phone.evaluate(() => document.documentElement.scrollWidth - innerWidth);
		if (overflow > 0) {
			tooWide.push(`${path} is ${overflow} px too wide`);
		}
	}
	expect(tooWide).toEqual([]);
});

// ---------------------------------------------------------------- the account again

await stage('time zone', ['sign in'], async () => {
	await follow(user.email);
	const zone = page.getByLabel('Time zone');
	await expect(zone).toHaveValue('Asia/Novosibirsk');
	await zone.selectOption('America/New_York');
	await button('Save').click();
	await expect(page.getByText('Saved.')).toBeVisible();
	await page.reload();
	await expect(zone).toHaveValue('America/New_York');
});

await stage('API token', ['sign in'], async () => {
	await page.goto('/account');
	await page.getByLabel('Name').fill('Walk');
	await button('Create token').click();
	const token = await page.getByLabel('New API token').inputValue();
	const list = () => fetch(`${base}/api/v1/monitors`, { headers: { Authorization: `Bearer ${token}` } });
	expect((await list()).status).toBe(200);
	await button('Revoke').click();
	await expect(button('Revoke')).toHaveCount(0);
	expect((await list()).status).toBe(401);
});

await stage('API documentation', [], async () => {
	const visitor = await open();
	await visitor.goto('/swagger-ui.html');
	await expect(visitor.getByRole('heading', { name: 'Nightjar API' })).toBeVisible();
	await expect(visitor.getByText('/api/v1/monitors').first()).toBeVisible();
});

await stage('reset the password', ['sign in'], async () => {
	const other = await open();
	await other.goto('/login');
	await follow('Forgot your password?', other);
	await other.getByLabel('Email').fill(user.email);
	await button('Send the link', other).click();
	await expect(other.getByRole('status').first()).toContainText('a link is on its way');
	await other.goto(linkIn(await mail(/password/i)));
	await other.getByLabel('New password').fill('another long passphrase');
	await button('Save the password', other).click();
	await other.waitForURL('**/login?reset');
	// It signs every session out, and the old password stops working.
	await page.goto('/');
	await expect(page).toHaveURL(/\/login$/);
	await signIn(page);
	await expect(page.locator('#login-alert')).toContainText('Invalid email or password');
	user.password = 'another long passphrase';
	await signIn(page);
	await page.waitForURL(`${base}/`);
});

await stage('change the password', ['reset the password'], async () => {
	const change = async (current, next) => {
		await page.getByLabel('Current password').fill(current);
		await page.getByLabel('New password').fill(next);
		await button('Change password').click();
	};
	await page.goto('/account');
	await change('not the password', 'a third long passphrase');
	await expect(page.getByRole('alert')).toContainText('The password is wrong');
	await change(user.password, 'a third long passphrase');
	await page.waitForURL('**/login?reset');
	user.password = 'a third long passphrase';
	await signIn(page);
	await page.waitForURL(`${base}/`);
});

await stage('two-factor authentication and new recovery codes', ['sign in'], async () => {
	await page.goto('/account');
	const section = page.locator('#two-factor');
	await section.getByLabel('Your password, to set it up').fill(user.password);
	await button('Set up', section).click();
	const key = await section.locator('p', { hasText: 'Key:' }).locator('code').textContent();
	await section.getByLabel('Code from the app').fill(totp(key));
	await button('Turn on', section).click();
	const codes = section.locator('.codes code');
	await expect(codes).toHaveCount(10);
	const first = await codes.first().textContent();

	const renew = section.getByLabel('Your password, to make new recovery codes');
	await renew.fill('not the password');
	await button('Make new codes', section).click();
	await expect(section.getByRole('alert')).toContainText('The password is wrong');
	await renew.fill(user.password);
	await button('Make new codes', section).click();
	await expect(section.getByRole('status')).toContainText('no longer work');
	await expect(codes).toHaveCount(10);
	expect(await codes.allTextContents()).not.toContain(first);

	await section.getByLabel('Your password, to turn it off').fill(user.password);
	await button('Turn off', section).click();
	await expect(button('Set up', section)).toBeVisible();
});

await stage('delete and sign out', ['add a monitor', 'publish a status page'], async () => {
	await page.goto(user.statusPage);
	await button('Delete').click();
	await page.waitForURL('**/status-pages');
	await expect(page.getByText('No status pages yet')).toBeVisible();
	await page.goto(user.monitor);
	await button('Delete').click();
	await page.waitForURL(`${base}/`);
	await expect(link('Inside')).toBeVisible();
	await expect(page.getByText('Web shop')).toHaveCount(0);
	expect((await page.request.get(user.monitor)).status()).toBe(404);
	await button('Sign out').click();
	await page.waitForURL('**/login**');
	await page.goto('/');
	await expect(page).toHaveURL(/\/login$/);
});

// ---------------------------------------------------------------- the report

await browser.close();
const count = (result) => stages.filter((one) => one.result === result).length;
const summary = `${count('passed')} passed, ${count('failed')} failed, ${count('skipped')} skipped, `
	+ `${pageProblems.length} page problems`;
writeFileSync(join(out, 'report.json'), JSON.stringify({ summary, stages, pageProblems }, null, 2));
writeFileSync(join(out, 'report.md'), [
	`# Walk: ${summary}`, '',
	'| # | Stage | Result | Seconds | Screenshot |', '| --- | --- | --- | ---: | --- |',
	...stages.map((one, i) => `| ${i + 1} | ${one.name} | ${one.result} | ${one.seconds ?? ''} | ${one.screenshot ?? ''} |`),
	...stages.filter((one) => one.detail).flatMap((one) => ['', `## ${one.name}: ${one.result}`, '', '```', one.detail, '```']),
	...(pageProblems.length ? ['', '## Page problems', '',
		...pageProblems.map((one) => `- **${one.stage}** (${one.url}): ${one.text}`)] : []),
	'',
].join('\n'));
pageProblems.forEach((one) => console.log(`PROBLEM during "${one.stage}": ${one.text}`));
console.log(`\n${summary}\nReport and screenshots: ${out}`);
process.exit(count('failed') || pageProblems.length ? 1 : 0);
