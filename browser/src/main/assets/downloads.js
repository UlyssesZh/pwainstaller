(function () {
	if (window.__pwaDownloadLinks) {
		return;
	}
	var links = [];

	function key(url) {
		return String(url).split('#')[0];
	}

	function freeze(record) {
		if (record.link) {
			record.url = record.link.href;
			record.download = record.link.hasAttribute('download')
				? record.link.getAttribute('download').slice(0, 1024)
				: null;
			delete record.link;
		}
		return record;
	}

	window.__pwaDownloadLinks = function (urls) {
		var now = Date.now();
		links = links
			.filter(function (link) {
				return now - link.time < 30000;
			})
			.map(freeze);
		for (var i = links.length - 1; i >= 0; i--) {
			if (
				urls.some(function (url) {
					return key(url) === key(links[i].url);
				})
			) {
				return links.splice(i, 1)[0];
			}
		}
		// Some WebViews omit download requests from shouldInterceptRequest and
		// report only the final redirect URL. Native code verifies this candidate's
		// redirect chain before using its attributes.
		var candidate = links.pop();
		if (candidate) {
			candidate.unmatched = true;
		}
		return candidate || null;
	};

	addEventListener(
		'click',
		function (event) {
			var path = event.composedPath ? event.composedPath() : [];
			var link = path.find(function (node) {
				return node.tagName === 'A' || node.tagName === 'AREA';
			});
			if (!link && event.target.closest) {
				link = event.target.closest('a,area');
			}
			if (!link) {
				return;
			}
			// Record synchronously: older providers may notify native code before
			// the microtask checkpoint. Freeze attributes after the site's handlers.
			var record = { url: link.href, page: location.href, time: Date.now(), link: link };
			links.push(record);
			links = links.slice(-16);
			Promise.resolve().then(function () {
				if (event.defaultPrevented || !link.href) {
					links = links.filter(function (entry) {
						return entry !== record;
					});
					return;
				}
				freeze(record);
			});
		},
		true,
	);
})();
