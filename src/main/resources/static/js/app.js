// Behaviour shared by all pages. No inline scripts: the CSP forbids them.
(() => {
	'use strict';

	const cookie = (name) => document.cookie.split('; ')
		.find((part) => part.startsWith(name + '='))?.slice(name.length + 1);

	// Unsafe requests must echo the CSRF cookie in a header.
	document.addEventListener('htmx:configRequest', (event) => {
		const token = cookie('XSRF-TOKEN');
		if (token) {
			event.detail.headers['X-XSRF-TOKEN'] = decodeURIComponent(token);
		}
	});

	const toast = (message) => {
		const element = document.getElementById('toast');
		element.textContent = message;
		element.hidden = false;
		clearTimeout(element.timer);
		element.timer = setTimeout(() => { element.hidden = true; }, 5000);
	};

	// 4xx responses carry their own message in the swapped fragment.
	document.addEventListener('htmx:responseError', (event) => {
		if (event.detail.xhr.status >= 500) {
			toast('Something went wrong on our side. Please try again.');
		}
	});
	document.addEventListener('htmx:sendError', () => toast('The server could not be reached.'));

	// Times arrive in UTC; show them in the viewer's time zone.
	const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' });
	const dateTimeSeconds = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' });
	const day = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' });
	const shortTime = new Intl.DateTimeFormat(undefined, { hour: '2-digit', minute: '2-digit' });
	const shortDay = new Intl.DateTimeFormat(undefined, { month: 'short', day: 'numeric' });

	const formatStart = (iso, daily) => (daily ? day : dateTime).format(new Date(iso));

	const localizeTimes = (root) => {
		root.querySelectorAll('time[datetime]').forEach((element) => {
			const format = element.hasAttribute('data-seconds') ? dateTimeSeconds : dateTime;
			element.textContent = element.dataset.daily === 'true'
				? day.format(new Date(element.dateTime))
				: format.format(new Date(element.dateTime));
		});
		root.querySelectorAll('.strip .cell[data-start]').forEach((cell) => {
			const text = formatStart(cell.dataset.start, cell.dataset.daily === 'true') + ': ' + cell.dataset.summary;
			cell.title = text;
			cell.setAttribute('aria-label', text);
		});
	};

	const css = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();

	// One y-axis in milliseconds; the table under the chart holds the same numbers.
	const drawLatency = (canvas) => {
		const rows = [...canvas.closest('.card').querySelectorAll('.latency-table tbody tr')];
		const daily = canvas.dataset.daily === 'true';
		const value = (row, key) => (row.dataset[key] ? Number(row.dataset[key]) : null);
		const series = (label, key, color) => ({
			label,
			data: rows.map((row) => value(row, key)),
			borderColor: color,
			backgroundColor: color,
			borderWidth: 2,
			// A point with no neighbour would draw no line at all.
			pointRadius: (context) => {
				const data = context.dataset.data;
				const i = context.dataIndex;
				return data[i] != null && data[i - 1] == null && data[i + 1] == null ? 3 : 0;
			},
			pointHoverRadius: 4,
			pointHoverBorderWidth: 2,
			pointHoverBorderColor: css('--surface'),
			spanGaps: false,
			tension: 0.25,
		});
		Chart.getChart(canvas)?.destroy();
		new Chart(canvas, {
			type: 'line',
			data: {
				labels: rows.map((row) => new Date(row.dataset.start)),
				datasets: [
					series('Average', 'avg', css('--series-1')),
					series(daily ? 'p95 (highest hourly)' : 'p95', 'p95', css('--series-2')),
				],
			},
			options: {
				animation: false,
				maintainAspectRatio: false,
				interaction: { mode: 'index', intersect: false },
				plugins: {
					legend: { display: false },
					tooltip: {
						callbacks: {
							title: (items) => formatStart(items[0].label, daily),
							label: (item) => ` ${item.dataset.label}: ${item.formattedValue} ms`,
						},
					},
				},
				scales: {
					x: {
						grid: { display: false },
						border: { color: css('--axis') },
						// Labels at round local times: midnights for a week, every third hour for a day.
						ticks: {
							color: css('--text-2'),
							autoSkip: false,
							maxRotation: 0,
							callback(value, index) {
								const date = new Date(this.getLabelForValue(value));
								if (daily) {
									return index % Math.ceil(rows.length / 8) === 0 ? shortDay.format(date) : null;
								}
								if (rows.length > 48) {
									return date.getHours() === 0 ? shortDay.format(date) : null;
								}
								return date.getHours() % 3 === 0 ? shortTime.format(date) : null;
							},
						},
					},
					y: {
						beginAtZero: true,
						grid: { color: css('--grid') },
						border: { display: false },
						ticks: { color: css('--text-2'), callback: (v) => `${v} ms`, maxTicksLimit: 5 },
					},
				},
			},
		});
	};

	const initialize = (root) => {
		localizeTimes(root);
		root.querySelectorAll('canvas[data-latency-chart]').forEach(drawLatency);
	};

	// htmx:load fires for the page and for every swapped fragment.
	document.addEventListener('htmx:load', (event) => initialize(event.detail.elt));

	window.Nightjar = { toast };
})();
