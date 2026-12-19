// The site that the stand's monitors watch, and the receiver of their webhooks.
// From inside the stand: http://target:9000/site and http://target:9000/hook.
// From the host, http://localhost:19000:
//   POST /control?up=false   break the site (503); up=true repairs it
//   GET  /hooks              every webhook received so far, with headers and raw body
import { createServer } from 'node:http';

let up = true;
const hooks = [];

createServer(async (request, response) => {
	const url = new URL(request.url, 'http://target');
	const chunks = [];
	for await (const chunk of request) {
		chunks.push(chunk);
	}
	const answer = (status, body) => {
		response.writeHead(status, { 'Content-Type': typeof body === 'string' ? 'text/html' : 'application/json' });
		response.end(typeof body === 'string' ? body : JSON.stringify(body));
	};
	switch (url.pathname) {
		case '/site':
			return up ? answer(200, '<h1>Welcome to the shop</h1>') : answer(503, '<h1>Out of order</h1>');
		case '/control':
			if (request.method === 'POST') {
				up = url.searchParams.get('up') !== 'false';
			}
			return answer(200, { up });
		case '/hook':
			hooks.push({ headers: request.headers, body: Buffer.concat(chunks).toString() });
			return answer(200, {});
		case '/hooks':
			return answer(200, hooks);
		default:
			return answer(404, 'Not found');
	}
}).listen(9000);

process.on('SIGTERM', () => process.exit(0));
