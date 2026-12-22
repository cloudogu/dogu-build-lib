# Changelog
All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]
### Added
- `Cypress` option `tags`: the Cucumber tag filter for `@badeball/cypress-cucumber-preprocessor`. Passed as `--expose tags=...` from Cypress 15.17 on (where preprocessor v27 and above reads it), else as `--env tags=...,TAGS=...` (lowercase for preprocessor v25 and above, uppercase for older ones). The Cypress version comes from the `cypressImage` tag, plain or long (`cypress-15.17.0-node-...`); `latest` and digests count as older. Pipelines no longer have to pick the flag themselves. A dogu on Cypress 15.17 or above needs preprocessor v27 or above
- `Cypress` option `additionalCypressConfig`: extra `--config` values, merged into the library's single `--config` flag. Values with characters the shell would interpret are single-quoted. `screenshotsFolder` and `videosFolder` fail the run, because the library cleans and archives only its own folders (see `artifactPathPrefix`)

### Changed
- Extra values extend the library's and never replace them: `additionalCypressEnv` can't override `TAGS` from `tags`, and `additionalCypressConfig` can't override `screenshotOnRunFailure` or `video`
- A run logs a warning when `additionalCypressArgs` repeats a flag the library sets itself (`--config`/`-c`; `--env`/`-e` or `--expose`/`-x` when the library sets them), because Cypress keeps only the last one and the library's flag is lost. The command line stays unchanged. The check runs before the image pull. A future major release will fail the run instead

## [v5.1.1] - 2026-12-18
### Fixed
- `MultiNodeEcoSystem.destroy()` fails right away when `coder delete` fails, instead of after 300 seconds
- `MultiNodeEcoSystem.destroy()` handles a workspace with another running build (409 "already active"), e.g. the autostop after one hour: it succeeds if the workspace is already being deleted, otherwise it waits for the build and retries the delete. Before, the stage failed and the workspace was left running

## [v5.1.0] - 2026-12-11
### Added
- `provision()` takes `preemptible` (default `true`): `false` creates a VM that GCE can't preempt. A preempted VM stops for good, which breaks long runs such as upgrade tests
- `EcoSystem.diskType`: the GCE disk type of the classic VM, set before `provision()`

### Changed
- Classic VMs get a `pd-balanced` disk instead of `pd-standard`. Database migrations on the HDD-backed `pd-standard` were bound by commit latency: a fresh Easy8 install took over 30 minutes at 6 % CPU. Set `diskType = "pd-standard"` for the old behavior

## [v5.0.1] - 2026-12-09
### Fixed
- `MultiNodeEcoSystem.destroy()` deletes the coder workspace also when `setup()` failed, e.g. on a GCP quota. Before, the workspace and its GKE cluster were left running

### Changed
- Build: CI uses ces-build-lib 6.1.1 on the cpu2mem4 workers, pom.xml no longer depends on ces-build-lib, Maven plugin and test dependency updates (no effect on library users)

### Security
- Update groovy-all to 2.4.21 and snakeyaml to 2.0 (build and test dependencies only, no effect on library users)

## [v5.0.0] - 2026-11-13
### Removed
- **BREAKING**: `Vagrant.installPlugin()`. Each vagrant call runs in a new container, so a plugin installed at runtime is gone before the next call. Add plugins to the vagrant-docker image instead

## [v4.3.0] - 2026-11-13
### Changed
- Vagrant runs in the `vagrant-docker` container image instead of on the Jenkins worker
- MultiNodeEcoSystem downloads goss with curl instead of wget
- EcoSystem.upgradeDogu() and Webhook read dogu.json with readJSON instead of jq

## [v4.2.0] - 2026-10-29
### Added
- `Webhook.notifyRelease()` to announce a release in Google Chat

### Changed
- Build: replace abandoned gmaven-plugin with gmavenplus and build with Maven 3.10.0 in CI, so tests run on current JDKs (no effect on library consumers)

## [v4.1.1] - 2026-10-27
### Fixed
- MultiNodeEcoSystem.destroy() blocked on the full coder workspace teardown; it now detaches once deletion is confirmed underway

## [v4.1.0] - 2026-10-21
### Added
- MultiNodeEcoSystem overrides for installDogu/purgeDogu/startDogu/upgradeDogu/waitUntilAvailable, enabling TestDoguUpgrade on MultiNode (previously Classic-only)
- MultiNodeEcoSystem's k8s namespace is now configurable (was hardcoded to "ecosystem")

### Changed
- **Deprecated**: installDogu(String doguFullName) is now installDogu(String doguFullName, String doguVersion = "").

### Fixed
- MultiNodeEcoSystem.waitForDogu silently timed out after 5 minutes instead of failing the build; it now fails after 20 minutes, matching EcoSystem's cesapp --timeout 1200
- MultiNodeEcoSystem.restartDogu ignored the configured namespace, landing the DoguRestart CR in the kubeconfig's default namespace instead

## [v4.0.0] - 2026-10-08
### Fixed
- upgradeDogu() read dogu.json's top-level Version field only, instead of matching every "Version" occurrence in the file

### Changed
- **BREAKING**: increaseDoguReleaseVersionByOne(String) now takes a plain dogu version (e.g. "2.222.4-1"), not a raw dogu.json "Version" line fragment

## [v3.6.0] - 2026-10-06
### Added
- additionalCypressEnv config to pass extra --env values to cypress
- artifactPathPrefix config to namespace archived cypress videos/screenshots

### Fixed
- shell word-splitting of additionalCypressEnv values

## [v3.5.11] - 2026-09-09
### Changed
- make machineType configurable
- set machineType default to n2-standard-4

## [v3.5.10] - 2026-09-08
### Changed
- do not set "Base Components" for MultiNodeEcoSystem to use the default version from ecosystem-core

## [v3.5.9] - 2026-09-02
### Changed
- disable gcp preemptible mode for vagrant ces machines

## [v3.5.8] - 2026-08-31
### Fixed
- fix insufficient character escape

## [v3.5.7] - 2026-08-31
### Changed
- use long-form password flag for compatibility with all vagrant images

## [v3.5.6] - 2026-08-27
### Changed
- [#90] switched from google-cloud-sdk-gke-gcloud-auth-plugin to google-cloud-cli-gke-gcloud-auth-plugin 
  because the package was renamed

## [v3.5.5] - 2026-07-24
### Security
- transfer the registry password via a password file instead of a cleartext `cesapp login` argument

## [v3.5.4] - 2026-07-13
### Fixed
- Replace legacy apt-key command with gpg for google-cloud-sdk installation

## [v3.5.3] - 2026-04-15
### Changed
- use status loadbalancer ingress ip instead of spec.LoadbalancerIP for MN external IP

## [v3.5.2] - 2026-02-19
### Fixed
- pass values correct for multinode integration tests

## [v3.5.1] - 2025-12-12
### Fixed
- make backup.enabled and monitoring.enabled configurable

## [v3.5.0] - 2025-12-04
### Changed
- use ecosystem-core in setup of MultiNodeEcoSystem

### Fixed
- use jenkins-worker for downloading wget, so wget is not mandatory within dogu-images

## [v3.4.2] - 2025-08-27
### Fixed
- use preset 'none' due to coder version update

## [v3.4.1] - 2025-08-27
### Fixed
- use goss binaries in tmp directory

## [v3.4.0] - 2025-08-22
### Fixed
- Failsafe for first pipeline-build with empty clustername

## [v3.3.0] - 2025-08-22
### Added
- EcoSystem for Multinodecluster to run Integrationtests on MN

## [v3.2.0] - 2025-04-10
### Changed
- Add timeout parameter to provision function 

## [v3.1.0] - 2025-01-22
### Changed
- Use Ubuntu 24.04 based image family for EcoSystem provisioning; #62

## [v3.0.0] - 2024-12-12
### Added
- [#58] Add function to copy Dogu images to the Jenkins worker

This release contains a **breaking change**. All Trivy-specific functionality has been removed.
See [Scan Dogu image with Trivy](https://github.com/cloudogu/ces-build-lib/tree/main?tab=readme-ov-file#scan-dogu-image-with-trivy) for migration.

### Removed
- Removed all Trivy-specific functionality. Please use the Trivy class of the [ces-build-lib](https://github.com/cloudogu/ces-build-lib)

## [v2.6.0] - 2024-11-25
### Added
- [#56] function to push a pre release to registry

## [v2.5.1] - 2024-11-22
### Fixed
- [#54] print verify output to jenkins console and append the result as build artifact

## [v2.5.0] - 2024-09-27
### Added
- [#49] Add feature to use a .trivyignore file to ignore cve that are false positives 

## [v2.4.0] - 2024-09-18
### Changed
- Relicense to AGPL-3.0-only

## [v2.3.1] - 2023-09-13
### Changed
- [#45] Changed the default password to comply with the default password-rules of the ecosystem
  - Since CAS 7.0 the password-compliance is checked on every login and forces a password-change if a password is not compliant
  - This prevents these "weak password"-warnings and allows the integration-tests to be executed without problems

## [v2.3.0] - 2023-09-13
### Removed
- [#43] Argument of type `EcoSystem` from `update()`-method

### Added
- [#43] New dogu version as overloaded argument to `update()`-method

## [v2.2.0] - 2023-07-05
### Changed
- Update the correct  Cypress configuration file when changing the admin group (#40)
  - previously only the cypress.json file was changed which has been replaced in cypress version 10+ with the cypress.config.js
  - now depending on which of the files exists, the correct file is changed
- Allow the configuration of the timeout for the verify command

## [v2.1.0] - 2023-04-24
### Added
- Trivy scan feature to scan Dogus for possible security issues (#38)

## [v2.0.0] - 2023-01-31
### Removed
- [#36] Remove functions `lintDockerfile()` and `shellCheck` to `ces-build-lib`
  - see [ces-build-lib](https://github.com/cloudogu/ces-build-lib)

## [v1.11.0] - 2023-01-30 (Deprecated)
> This Release is deemed deprecated in favor of [v2.0.0] because of wrong semantic versioning.
### Removed
- [#36] Remove functions `lintDockerfile()` and `shellCheck` to `ces-build-lib`
  - see [ces-build-lib](https://github.com/cloudogu/ces-build-lib)

## [v1.10.0] - 2022-10-19
### Added
- [#34] Option to configure the namespace used in upgrade test.

## [v1.9.0] - 2022-10-19
### Added
- [#32] Option to configure the machine type for the provisioned machine. 

## [v1.8.0] - 2022-10-12
### Added
- Add upgradeFromPreviousRelease function to support dogu upgrade tests; #29

## [v1.7.0] - 2022-10-12
### Added
- [#28] Add `changeAdminGroup` to `EcoSystem`-class to change the admin group of the EcoSystem.
- [#28] Add `restartDogu` to `EcoSystem`-class to restart a dogu.
- [#28] Add `updateCypressConfiguration` to `Cypress`-class to update the current configuration with the newest admin 
   group.

## [v1.6.0] - 2021-12-14
### Added
- Option for additional purge parameters; #26

## [v1.5.1] - 2021-11-17
### Fixed
- Calling the sleep function without the script executor, making `waitUntilAvailable` unusable in production

## [v1.5.0] - 2021-11-16
### Added
- Function `waitUntilAvailable(doguName, timeout)` to wait until the dogu is ready for interaction

## [v1.4.1] - 2021-09-20
### Fixed
- A new EcoSystem image has been released which is not compatible with the previous version.
  The disk size has increased from 64 GB to 100 GB.

## [v1.4.0] - 2021-09-09
### Added
- allows the passing of `registryConfigEncrypted` entries for the setup configuration; #20

## [v1.3.0] - 2021-05-05
### Added
- method to run integration tests based on cypress. See [README](README.md) - Section Cypress for more information (#18)

## [v1.2.0] - 2021-01-11
### Added
- Add method to purge dogu without removing container or image
  
### Fixed
- Fix integration test steps for yarn and maven

## [v1.1.1] - 2020-12-14
### Added
- Add methods to install, purge, upgrade and start dogus
- Add methods to run maven and yarn integration tests
- Add parameters to test exection with yarn and maven
  - boolean flag to control video recording
  - argument list to pass additional environment variables

## [v1.0.0] - 2020-06-09
First release of the dogu-build-lib!
