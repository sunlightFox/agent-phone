# Final4 lane E report

## Scope and changed files

- mcp/src/main/kotlin/dev/agentphone/mcp/FsTools.kt adds the self-contained ToolRegistry.registerFsTools(root: File) extension and the fs_list / fs_read handlers.
- mcp/src/test/kotlin/dev/agentphone/mcp/FsToolsTest.kt exercises calls through ToolRegistry and ToolDispatcher.
- dsh-runtime/src/main/kotlin/dev/agentphone/dsh/runtime/HomeSeeds.kt implements seed replacement, backups, state tracking, and rollback.
- dsh-runtime/src/main/kotlin/dev/agentphone/dsh/runtime/RuntimePreparer.kt applies seeds on both the valid-generation fast path and generation publication path.
- dsh-runtime/src/test/kotlin/dev/agentphone/dsh/runtime/RuntimePreparerTest.kt covers update, backup, legacy migration, user data retention, and rollback.
- scripts/dsh-seed/AGENTS.md documents the files directory and fs tool workflow.
- scripts/dsh-seed/profiles/web/cordis.patch.yml keeps tool-fs-search disabled with an Android limitation note and the MCP fs replacement.
- FS2-REPORT.md records the implementation and verification.

No app, bridge, catalog, engine, desktop, probe, settings, or other protected paths were changed. Nothing was committed or pushed.

## Filesystem tools

The caller passes the root directory. Production should pass context.filesDir, so all of the app's files/ tree is visible, including dsh home, settings, credentials, and other files inside it. There is no root-internal blacklist. The only excluded paths are outside that root.

fs_list accepts optional path, recursive, maxDepth, and offset. Empty path and . select the root. Entries have name, relative path, type, size in bytes, and modifiedAt in epoch milliseconds, sorted directories first and then by name. Non-recursive listings return at most 500 entries and support offset pagination. Recursive listings allow depth 1–4 and return at most 1000 entries. Recursive totalExact becomes false and total is a lower bound when the cap is reached.

fs_read requires path and accepts byte-based offset and limit. The default limit is 65536 bytes and the maximum is 65536. truncated and nextOffset support continued reads. The returned text is valid UTF-8 and page boundaries stay at UTF-8 character boundaries. NUL or invalid UTF-8 returns BINARY_FILE plus size, without text.

Both tools use SideEffect.READ_ONLY and closed JSON schemas with additionalProperties=false. Errors are returned as ToolResult(isError=true) with a string content.code. The bridge error enum does not define filesystem-specific values, so the fs error code is kept in structured content instead of the typed enum field. Codes include NOT_FOUND with parentPath and up to 20 parentEntries, PATH_DENIED, NOT_DIRECTORY, NOT_FILE, BINARY_FILE, INVALID_RANGE, and IO_ERROR. Absolute paths, .., and all symlinks are rejected. Canonical containment is checked against the configured root.

Integration call for the final4 registry:

    registry.registerFsTools(context.filesDir)

The final4 tool count is expected to increase from 18 to 20 after this call. The app-side registration was deliberately left to its owning lane.

## Seed update behavior

dsh/.seed-state records the SHA-256 last applied for each seeded home-relative path. A missing seed is copied. If a destination matches the previous recorded hash, a new packaged seed replaces it. A modified destination, or a destination in a legacy home without a recorded hash, is backed up in the same directory as filename.bak-short-sha256-unique-suffix before replacement. If the destination already matches the new seed, it is left in place and its current hash is recorded. Non-seed home files, including model settings and credentials, are not enumerated or rewritten.

Each replacement uses a temporary file and move. The current generation fast path and new-generation publish callback both apply seeds. If preparation or generation publication fails after seed changes begin, prior destinations and the state record are restored, newly created files are removed, and newly created user-edit backups are removed. On successful publication, rollback snapshots are deleted and user-edit backups are retained. If an I/O failure also prevents rollback, the original snapshot is left in the home directory as a recoverable hidden temporary file.

DshSessionManager.startOnWorker invokes its supplied prepare function for a new session, and AndroidDshSessions supplies catalog.dshRuntime::prepare. The already-alive session reuse branch returns before prepare. A caller that uses only isCurrent() and skips prepare will not apply new seeds. Seed updates therefore take effect at the next new-session prepare.

## Seed asset note

The source seed changes do not alter an already-built dsh bundle. Run scripts/build-dsh-assets.py as part of the asset-generation lane so updated AGENTS.md and cordis.patch.yml enter the packaged dsh assets.

## Verification and remaining work

Muse independently ran the following command.

    ./gradlew --offline --max-workers=2 :mcp:test :dsh-runtime:test

The first-run result was mcp 25 tests 2 failed. Both were FsToolsTest.kt expectation errors, one for deterministic directory/name ordering and one for the Long nextOffset value. Both expectations were corrected; Muse reran with cleanTest: BUILD SUCCESSFUL, mcp 25 tests 0 failures (FsToolsTest 6), dsh-runtime 36 tests 0 failures. Host stand-in evidence (simulated files/ tree, real ToolRegistry+ToolDispatcher calls: fs_list root/recursive, fs_read AGENTS.md paged, package.json NOT_FOUND with parentEntries, ../ and absolute path PATH_DENIED) saved at ~/workspace/agent-phone-lanes/reports/fs2-evidence.txt. Not device-validated. git diff --check completed without whitespace errors.

No full-repository build or APK assembly is in scope. No device validation was performed in this lane. Verify final registry wiring, the resulting 20-tool handshake, and packaged seed update on device in the integration lane.
