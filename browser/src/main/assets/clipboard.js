(function () {
	'use strict';
	if (
		!window.isSecureContext ||
		window.top !== window ||
		window.__pwaClipboardInstalled ||
		!window.__pwaClipboardWrite
	) {
		return;
	}
	const bridge = window.__pwaClipboardWrite;
	const supported = ['image/png', 'text/plain'];
	const limit = 16 * 1024 * 1024;
	let sequence = 0;
	let waiting = null;
	let busy = false;

	function failure(name) {
		return new DOMException('Clipboard write failed: ' + name, name);
	}

	bridge.onmessage = function (event) {
		let result;
		try {
			result = JSON.parse(event.data);
		} catch (error) {
			return;
		}
		if (!waiting || result.id !== waiting.id) {
			return;
		}
		const current = waiting;
		waiting = null;
		clearTimeout(current.timer);
		if (result.error) {
			current.reject(failure(result.error));
		} else {
			current.resolve();
		}
	};

	function send(id, message) {
		return new Promise(function (resolve, reject) {
			const timer = setTimeout(function () {
				waiting = null;
				reject(failure('NotAllowedError'));
			}, 125000);
			waiting = { id: id, resolve: resolve, reject: reject, timer: timer };
			try {
				bridge.postMessage(JSON.stringify(Object.assign({ id: id }, message)));
			} catch (error) {
				clearTimeout(timer);
				waiting = null;
				reject(error);
			}
		});
	}

	async function fallback(items) {
		if (busy || document.visibilityState !== 'visible' || !document.hasFocus()) {
			throw failure('NotAllowedError');
		}
		const item = Array.from(items)[0];
		if (!item) {
			return;
		}
		const types = Array.from(item.types);
		if (
			!types.length ||
			types.some(function (type) {
				return supported.indexOf(type) < 0;
			})
		) {
			throw failure('NotSupportedError');
		}
		busy = true;
		try {
			const blobs = await Promise.all(
				types.map(function (type) {
					return item.getType(type);
				}),
			);
			let total = 0;
			const parts = blobs.map(function (blob, index) {
				if (!(blob instanceof Blob) || blob.type !== types[index]) {
					throw failure('DataError');
				}
				total += blob.size;
				if (total > limit || (blob.type === 'text/plain' && blob.size > 256 * 1024)) {
					throw failure('DataError');
				}
				return { type: blob.type, size: blob.size };
			});
			const id = 'write-' + ++sequence + '-' + Date.now();
			await send(id, { action: 'begin', parts: parts });
			for (let part = 0; part < blobs.length; part++) {
				const bytes = new Uint8Array(await blobs[part].arrayBuffer());
				for (let offset = 0; offset < bytes.length; offset += 49152) {
					const chunk = bytes.subarray(offset, offset + 49152);
					const data = btoa(String.fromCharCode.apply(null, chunk));
					await send(id, { action: 'chunk', part: part, data: data });
				}
			}
			await send(id, { action: 'commit' });
		} finally {
			busy = false;
		}
	}

	if (typeof window.ClipboardItem !== 'function') {
		window.ClipboardItem = class ClipboardItem {
			constructor(data) {
				this.types = Object.freeze(Object.keys(data));
				if (!this.types.length) {
					throw new TypeError('ClipboardItem needs at least one representation');
				}
				this.presentationStyle = 'unspecified';
				this.getType = function (type) {
					if (this.types.indexOf(type) < 0) {
						return Promise.reject(failure('NotFoundError'));
					}
					return Promise.resolve(data[type]).then(function (value) {
						return typeof value === 'string' ? new Blob([value], { type: type }) : value;
					});
				};
			}

			static supports(type) {
				return supported.indexOf(type) >= 0;
			}
		};
	}
	const clipboard = navigator.clipboard || {};
	const nativeWrite = typeof clipboard.write === 'function' ? clipboard.write.bind(clipboard) : null;
	const nativeWriteText = typeof clipboard.writeText === 'function' ? clipboard.writeText.bind(clipboard) : null;

	async function write(items) {
		const entries = Array.from(items);
		if (nativeWrite) {
			try {
				return await nativeWrite(entries);
			} catch (error) {
				if (error.name !== 'NotAllowedError' && error.name !== 'NotSupportedError') {
					throw error;
				}
			}
		}
		return fallback(entries);
	}

	async function writeText(text) {
		if (nativeWriteText) {
			try {
				return await nativeWriteText(text);
			} catch (error) {
				if (error.name !== 'NotAllowedError' && error.name !== 'NotSupportedError') {
					throw error;
				}
			}
		}
		return fallback([new ClipboardItem({ 'text/plain': new Blob([String(text)], { type: 'text/plain' }) })]);
	}

	try {
		Object.defineProperty(clipboard, 'write', { configurable: true, writable: true, value: write });
		Object.defineProperty(clipboard, 'writeText', { configurable: true, writable: true, value: writeText });
		if (!navigator.clipboard) {
			Object.defineProperty(navigator, 'clipboard', { configurable: true, value: clipboard });
		}
		window.__pwaClipboardInstalled = true;
	} catch (error) {
		// Some providers expose non-configurable native methods; leave them intact.
	}
})();
