// The same Node fallbacks as apps/js/webpack.config.d/okio-node-polyfills.js, for the same reason:
// okio's JS bundle requires Node's `os`, `path` and `fs`. Only `os` runs at class load
// (`Path.SYSTEM_TEMPORARY_DIRECTORY` calls `os.tmpdir()` when the FakeFileSystem each render-probe
// stages into is built), so it resolves to `os-browserify` (an npm dependency in build.gradle.kts);
// the other two resolve to empty modules. Without this webpack cannot resolve `os` and the worker
// throws as soon as it builds its filesystem.
config.resolve = config.resolve || {};
config.resolve.fallback = config.resolve.fallback || {};
config.resolve.fallback.path = false;
config.resolve.fallback.fs = false;
config.resolve.fallback.os = require.resolve('os-browserify/browser');
