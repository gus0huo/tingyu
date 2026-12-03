(function () {
  'use strict';
  const native = globalThis.TingyuLx;
  const callbacks = new Map();
  let nextId = 1, handler = null, initialized = false;
  const fail = error => native.finish(JSON.stringify({error: String(error && error.message || error).slice(0, 240)}));
  const bytes = (value, encoding = 'utf8') => {
    if (typeof value !== 'string') return new Uint8Array(value instanceof ArrayBuffer ? value : Array.from(value || []));
    if (encoding === 'base64') return Uint8Array.from(atob(value), c => c.charCodeAt(0));
    if (encoding === 'hex') {
      if (value.length % 2 || /[^0-9a-f]/i.test(value)) throw new Error('Invalid hex');
      return Uint8Array.from(value.match(/../g) || [], c => parseInt(c, 16));
    }
    const text = unescape(encodeURIComponent(value));
    return Uint8Array.from(text, c => c.charCodeAt(0));
  };
  const string = (value, encoding = 'utf8') => {
    const data = bytes(value);
    if (encoding === 'hex') return Array.from(data, c => c.toString(16).padStart(2, '0')).join('');
    let text = ''; for (const c of data) text += String.fromCharCode(c);
    if (encoding === 'base64') return btoa(text);
    return decodeURIComponent(escape(text));
  };
  const crypto = (action, args) => {
    const result = JSON.parse(native.utility(action, JSON.stringify(args)));
    if (result.error) throw new Error(result.error);
    return result.value;
  };
  Object.defineProperty(globalThis, '__tingyuHttp', {value(id, error, response) {
    const cb = callbacks.get(id); if (!cb) return;
    callbacks.delete(id);
    if (response && response.binary) response.body = bytes(response.body, 'base64');
    cb(error ? new Error(error) : null, response, response && response.body);
  }});
  Object.defineProperty(globalThis, '__tingyuStart', {value(info, rawScript, job) {
    const events = Object.freeze({request: 'request', inited: 'inited', updateAlert: 'updateAlert'});
    const lx = {
      env: 'mobile', version: '1.2.0', currentScriptInfo: Object.freeze({...info, rawScript}), EVENT_NAMES: events,
      on(event, callback) {
        if (event !== events.request || typeof callback !== 'function') throw new Error('Unsupported LX event');
        handler = callback;
      },
      send(event, data) {
        if (event === events.updateAlert) {
          native.update(JSON.stringify({log: String(data && data.log || '').slice(0, 1024),
            updateUrl: String(data && data.updateUrl || '').slice(0, 1024)}));
          return Promise.resolve();
        }
        if (event !== events.inited || initialized) return Promise.reject(new Error('Invalid LX initialization'));
        if (!data || !data.sources) throw new Error('Missing LX sources');
        initialized = true;
        // Run after the current script, including any synchronous errors, has settled.
        setTimeout(() => {
          const supported = Object.fromEntries(['wy', 'kg'].filter(key => data.sources[key]).map(key => [key, data.sources[key]]));
          if (!job) return native.finish(JSON.stringify({sources: supported}));
          const source = supported[job.source];
          if (!source || !source.actions.includes(job.action) || !source.qualitys.includes(job.info.type))
            return fail('插件不支持该平台或音质');
          Promise.resolve().then(() => {
            if (!handler) throw new Error('插件没有注册 request 事件');
            return handler.call(lx, job);
          }).then(url => {
            if (typeof url !== 'string' || url.length > 8192 || !/^https?:\/\//i.test(url)) throw new Error('插件未返回有效播放地址');
            native.finish(JSON.stringify({url}));
          }).catch(fail);
        }, 0);
        return Promise.resolve();
      },
      request(url, options, callback) {
        if (typeof options === 'function') { callback = options; options = {}; }
        if (callbacks.size >= 16) throw new Error('Too many LX requests');
        const id = nextId++;
        callbacks.set(id, callback);
        native.request(id, String(url), JSON.stringify(options || {}));
        return () => { callbacks.delete(id); native.cancel(id); };
      },
      utils: {
        buffer: {from: bytes, bufToString: string},
        crypto: {
          md5: value => crypto('md5', {value: String(value)}),
          randomBytes: size => bytes(crypto('random', {size}), 'base64'),
          aesEncrypt: (value, mode, key, iv) => bytes(crypto('aes', {value: string(bytes(value), 'base64'), mode,
            key: string(bytes(key), 'base64'), iv: string(bytes(iv), 'base64')}), 'base64'),
          rsaEncrypt: (value, key) => bytes(crypto('rsa', {value: string(bytes(value), 'base64'), key}), 'base64'),
        },
        zlib: {
          inflate: value => Promise.resolve(bytes(crypto('inflate', {value: string(bytes(value), 'base64')}), 'base64')),
          deflate: value => Promise.resolve(bytes(crypto('deflate', {value: string(bytes(value), 'base64')}), 'base64')),
        },
      },
    };
    Object.defineProperty(globalThis, 'lx', {value: Object.freeze(lx)});
    globalThis.addEventListener('error', event => fail(event.error || event.message));
    globalThis.addEventListener('unhandledrejection', event => fail(event.reason));
    try { (0, eval)(rawScript); } catch (error) { fail(error); }
  }});
})();
