# Release process

License scope and source availability: [LICENSING.md](https://github.com/normlanguage/Norm/blob/main/LICENSING.md). CLI distributions, compiler JARs and VSIX packages include licensing files from the repository root.

Norm releases are triggered by semantic Git tags. The SemVer value in the tag is the sole release-version source for the CLI, language server, VS Code extension, asset names, and GitHub Release. Published versions are never reused.

## Assets

Every release ships a self-contained CLI for each platform and one universal VS Code extension containing every supported CLI:

| Platform | CLI |
| --- | --- |
| Windows x64 | Directly executable and self-installing `norm.exe` |
| Linux x64 | `norm/bin/norm` in TAR.GZ |
| macOS Apple Silicon | `norm/bin/norm` in TAR.GZ |

Every platform uses the same runtime made from `bin`, compiler `lib`, and the JDK 25 `jlink` `runtime`. The Windows `norm.exe` embeds that directory unchanged and atomically expands it by version on first use. `norm.exe setup` installs the executable for the current user, updates the user `PATH` idempotently, and prepares the pinned GraalVM Community Native Image toolchain. The native toolchain is not duplicated inside the CLI and universal VSIX; Norm downloads the platform archive into `~/.norm/toolchains/native-image`, verifies the official SHA-256, and installs it atomically. The first native build uses the same process when setup was skipped.

`norm-language-support-vMAJOR.MINOR.PATCH.vsix` is the only extension asset. It selects a bundled runtime for the host operating system and architecture. Byte-identical JARs shared by every target live in the common extension library directory. The bundled scripts use both library directories. Norm does not publish platform-specific VSIX packages.

A new platform must first pass the same acceptance suite in continuous integration.

## Release gates

All platform CLIs and the universal VSIX are built before final acceptance. The toolchain suite covers language programs once through `ProgramExecutionTest`. Each platform verifies source execution, Java interoperability, one native build with three isolated executions, LSP and editor integration. Windows also checks portable execution and idempotent setup. VSIX validation checks all embedded runtimes and executes the host bundle. Editor integration loads the extension extracted from that same VSIX.

Framework adapter repositories own their samples and acceptance. Independent Web and ORM verification and performance scripts remain in [examples/scripts](https://github.com/normlanguage/examples/tree/main/scripts).

The workflow generates SHA-256 checksums and build provenance after every platform succeeds. Assets enter a draft release first and become public together; a failed platform prevents the entire release.

## Automation

The [CLI acceptance entry point](https://github.com/normlanguage/Norm/blob/main/cli/compiler/scripts/verify-cli.mjs) covers compiler delivery and generic Java interoperability.

The [release-target manifest](https://github.com/normlanguage/Norm/blob/main/cli/compiler/release-targets.json) is the sole machine definition for platforms, runners, distribution directories, launchers, and extension directories; the packager and [Release workflow](https://github.com/normlanguage/Norm/blob/main/.github/workflows/release.yml) both consume it. Regular CI verifies the toolchain. Native size is a separate manual workflow. The release workflow accepts only `vMAJOR.MINOR.PATCH` tags.

The [release model](https://github.com/normlanguage/Norm/blob/main/cli/compiler/scripts/release-model.mjs) validates versions and derives asset filenames. The [channel manifest generator](https://github.com/normlanguage/Norm/blob/main/cli/compiler/scripts/distribution-manifests.mjs) verifies actual Release assets against SHA256SUMS before generating Homebrew, Snapcraft, Scoop, and winget manifests. These are included in the Release; each channel still requires its own installation checks and review before publication. Snap classic confinement and the automatic `norm` alias require separate approval. Until approved, the command is `normlang.norm`; users can set a local alias with `snap alias normlang.norm norm`.

The [private Linux runtime staging](../../cli/compiler/scripts/linux-runtime.mjs) and [release selection and source verification](../../cli/compiler/scripts/release-publication.mjs) are shared by APT and RPM. The [APT keyring publication plan](../../cli/compiler/scripts/apt-publication.mjs), [APT package and repository entry point](../../cli/compiler/scripts/apt-repository.mjs), and [RPM package and repository entry point](../../cli/compiler/scripts/rpm-repository.mjs) provide channel-specific entry points; their [APT](../../cli/compiler/scripts/apt-acceptance.sh) and [RPM](../../cli/compiler/scripts/rpm-acceptance.sh) acceptance scripts verify signed-source installation, upgrade, removal, and execution as a regular user. The public publication repositories are [normlanguage/apt](https://github.com/normlanguage/apt) and [normlanguage/rpm](https://github.com/normlanguage/rpm).

Public releases should progressively adopt Windows Authenticode signing and Apple Developer ID signing with notarization. Until signing is available, release notes must state that the operating system may display an origin warning.

## Release notes

Release notes record only delivered language behavior, tooling changes, migration requirements, and known limitations. A release requires Chinese and English version records at the `major.minor` path derived from its tag. The latest implementation contract in the [version index](/versions/) defines the current boundary; future language specifications are not current compiler commitments.
