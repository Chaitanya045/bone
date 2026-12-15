# just-bash browser bundle (Apache-2.0)

`bone_just_bash.js.gz` is a minified, gzip-compressed browser bundle of
[`vercel-labs/just-bash`](https://github.com/vercel-labs/just-bash) v3.6.4 (Apache-2.0, see
`LICENSE`), built from `just-bash/browser` exposing `globalThis.BoneBash = { Bash, InMemoryFs,
defineCommand }` with a 3-line no-op `node:zlib` shim.

Loaded lazily into Bone's locked-down hidden sandbox `WebContents` (`Content-Security-Policy:
default-src 'none'; script-src 'unsafe-inline'`) to provide the AI agent's sandboxed POSIX shell.
