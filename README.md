![logo](resources/images/icon.png)

[![GitHub license](https://img.shields.io/github/license/cloudogu/dogu-build-lib.svg)](https://github.com/cloudogu/dogu-build-lib/blob/master/LICENSE)

# Dogu-build-lib

## About

dogu-build-lib is a shared library for [Jenkins pipelines](https://jenkins.io/doc/book/pipeline/). It adds functionality
to interact with the [Cloudogu EcoSystem](https://github.com/cloudogu/ecosystem)
and [Vagrant](https://www.vagrantup.com/) in general.

## Get started

- Install Plugin: [GitHub Groovy Libraries](https://wiki.jenkins.io/display/JENKINS/Pipeline+GitHub+Library+Plugin)
- Use in any Jenkinsfile as follows:

```groovy
@Library('github.com/cloudogu/dogu-build-lib@<COMMIT-ID>')
import com.cloudogu.ces.dogubuildlib.*
```

## Features

- [Ecosystem](#Ecosystem)
- [Vagrant](#Vagrant)
- [Cypress](#Cypress)
- [Webhook](#Webhook)

### Ecosystem

#### Get Started

```groovy
Ecosystem ecosystem = new EcoSystem(script, String gcloudCredentials, String sshCredentials)
// eg.
EcoSystem ecosystem = new EcoSystem(this, "gcloud-ces-operations-internal-packer", "jenkins-gcloud-ces-operations-internal")
```

#### Functions

- changeNamespace(String namespace) | change dogu namespace
- setVersion(String version) | define dogu version
- provision(String mountPath, machineType = "n1-standard-4", int timeoutInMinutes = 5) | provision to a specific path
- loginBackend(String credentialsId)  | login with credentials
- setup(config = [:]) | setup a ces instance based on a setup.json
- waitForDogu(String dogu) | wait until the dogu state is healthy
- waitUntilAvailable(String doguName, int timeout) | wait until a dogu is ready for interaction
- build(String doguPath) | build a dogu
- verify(String doguPath) | execute the goss tests
- push(String doguPath) | push dogu into registry
- destroy() | remove the generated ces instance
- collectLogs() | add logs as artifact to jenkins build
- purgeDogu(String doguName, String parameters = "") | executes cesapp purge command
- installDogu(String doguFullName, String doguVersion = "") | executes cesapp install command, optionally for a specific version
- upgradeDogu(newDoguVersion = "") | tests the dogu upgrade
- runYarnIntegrationTests() | runs yarn integration tests for the dogu
- runMavenIntegrationTests() | runs maven integration tests for the dogu
- upgradeFromPreviousRelease(String oldDoguVersionForUpgradeTest, String doguName, String namespace = "official") | upgrade dogu from previous version
- restartDogu(String doguName, boolean waitUntilAvailable=true) | Restarts a dogu and by default waits until it is available again.
- changeGlobalAdminGroup(String newAdminGroup) | Changes the global admin group to the given value.
- copyDoguImageToJenkinsWorker(String doguPath) | Copies the built Dogu image from the CES machine to the Jenkins worker and imports it into Docker

##### runCypressIntegrationTests():

```groovy
/**
 * Runs integration tests based on cypress. Is it necessary that the cypress integration test are inside a
 * relative path named `integrationTests` from the root.
 * @param version - The cypress image to use for running the integration tests. Default: "cypress/included:7.1.0".
 * @param enableVideoRecording - Determines whether cypress should record videos. Default: true.
 * @param enableScreenshotRecording - Determines whether cypress should record screenshots. Default: true.
 * @param timeoutInMinutes - Determines the complete timeout in minutes for the tests. Default: 15.
 * @param additionalDockerArgs - A list containing arguments that are given to docker.
 * @param additionalCypressArgs - A list containing argument that are given to cypress.
 */
void runCypressIntegrationTests(String cypressImage = "cypress/included:7.1.0", boolean enableVideoRecording = true, boolean enableScreenshotRecording = true, int timeoutInMinutes = 15, ArrayList<String> additionalDockerArgs = [], ArrayList<String> additionalCypressArgs = []) {
}
```

### Vagrant

#### Get Started

```groovy
Vagrant vm = new Vagrant(script, gcloudCredentials, sshCredentials)
```

#### Functions

- scp(String source, String target) | copy files to remote machine
- sync() | sync host and remote
- up() | start vm
- ssh() | connect to vm
- getExternalIP() | get ip for connection
- sshOut(String command) | execute command on vm
- destroy() | remove vm with all data

### Multinode-Ecosystem

In order to test dogus via integration test on a multinode system, the Ecosystem-Subclass MultinodeEcoystem can be used.
Since some functions behave differently in the multinode environment, the provision(...) method is omitted in the MultinodeEcosystem.
Calling provision(..) on a MultinodeEcosystem will raise an error

#### Setup-Configuration
To use the setup for a new coder cluster 
```groovy
multinodeEcosystem.setup(config)
```

Some parameters can be passed to the System.

- additionalDogus                  # List of dogus to install in ces
- additionalComponents             # List of components to install in ces
- adminUsername                    # admin login username
- adminPassword                    # admin password 
- adminGroup                       # name of the ces-admingroup
- clustername                      # name of an existing cluster (optional)
- versionEcosystemCore             # Version of ecosystem-core  e.g. 1.2.3 (optional)
- versionK8SComponentOperatorCrd   # Version of k8s-component-operator-crd  e.g. 1.2.3 (optional)
- versionK8SBlueprintOperatorCrd   # Version of k8s-blueprint-operator-crd  e.g. 1.2.3  (optional)
- enableBackup                     # enable Backup-Component-Stack (default: false)
- enableMonitoring                 # enable Monitoring-Component-Stack (default: false)

#### Functions

- provision(...) | unsupported in MultiNodeEcosystem - raises an error, use setup(config) instead
- setup(config = [:]) | create a Coder cluster from the MN-CES template
- getExternalIP() | get the k8s ingress IP of the cluster
- build(String doguPath) | build the dogu and deploy it into the cluster (`make build`)
- waitForDogu(String dogu) | wait until the dogu state is healthy
- waitUntilAvailable(String doguName, int timeout = 30) | wait until a dogu is ready for interaction
- verify(String dogu) | execute the goss tests
- installDogu(String doguFullName, String doguVersion = "") | applies a Dogu CR directly, optionally for a specific version (looks up the latest released version in the registry otherwise)
- purgeDogu(String doguName, parameters = "") | deletes the dogu's CR
- startDogu(String doguName) | no-op - installDogu already starts the dogu via the k8s-dogu-operator
- upgradeDogu(newDoguVersion = "") | rebuilds and redeploys the dogu with a new version
- restartDogu(String doguName, boolean waitUntilAvailable=true) | restarts a dogu and by default waits until it is available again
- changeGlobalAdminGroup(String newAdminGroup) | changes the global admin group to the given value
- runCypressIntegrationTests(config = [:]) | runs cypress integration tests against the cluster
- destroy() | deletes the Coder workspace, if one was created

### Multinode-Ecosystem from a blueprint

`MNBlueprintEcoSystem` extends `MultiNodeEcoSystem`. It creates the ecosystem from a fixed blueprint with pinned versions,
and runs the integration tests of all installed dogus.

```groovy
MNBlueprintEcoSystem ecoSystem = new MNBlueprintEcoSystem(this, "gcloud-credentials", "coder-credentials")
ecoSystem.setup([
    blueprintFile                 : "integrationTests/blueprint.yaml",
    versionEcosystemCore          : "2.1.0",
    versionK8SComponentOperatorCrd: "1.10.0",
    versionK8SBlueprintOperatorCrd: "3.3.0",
    configMaps                    : ["my-config": [key: "value"]],
])
ecoSystem.runBlueprintIntegrationTests([excludeDogus: ["official/redmine"]])
```

#### Setup-Configuration

Everything `MultiNodeEcoSystem.setup()` accepts, plus the options below. All dogus come from the blueprint:
"Necessary dogus" and "Additional dogus" are passed empty to the Coder template, and `additionalDogus` is ignored.

- blueprintFile or blueprint       # path to a blueprint/v3 YAML file in the workspace, or the YAML itself (required)
- versionEcosystemCore             # (required)
- versionK8SComponentOperatorCrd   # (required)
- versionK8SBlueprintOperatorCrd   # (required)
- configMaps                       # [name: [key: value]], applied after setup (optional)
- configMapFiles                   # list of manifest files, applied after setup (optional)
- keepWorkspaceOnFailure           # true keeps the Coder workspace if something fails, default false (optional)

The ecosystem-core chart is taken from the ITZ chart namespace `k8s-itz` (`MultiNodeEcoSystem` keeps using `k8s`),
so `versionEcosystemCore` must be a version of the chart in `k8s-itz` (it pulls in the regular ecosystem-core chart as a dependency), and the blueprint should be the ITZ blueprint.
The CRDs still come from `k8s`.

New Coder workspaces (Multinode-Ecosystem from a blueprint) are named `test-bp-<clusterSuffix><random>` instead of `test-mn-...`.
If `clustername` is set, setup fails when that workspace does not exist in Coder.

Limits of the Coder template:
- The template always installs official/cas, official/ldap and official/postfix in version "latest", whatever the blueprint says about them.
- ConfigMaps can only be applied after ecosystem-core and the blueprint are installed.
- `enableBackup` is ignored: the ITZ chart always installs Velero, so "Enable Backup" is always set to make the template create its Secret `velero-backup-target`. Backups themselves do not work without a bucket and credentials.

#### runBlueprintIntegrationTests(config = [:])

For every Dogu CR in the cluster, checks out the dogu's repo into `it-<dogu>` at tag `v<installed version>` and runs its
Cypress tests. Dogus without `integrationTests/cypress.config.*` are skipped (repos with the old `cypress.json` too).
The Cypress image is taken from the cypress version in `integrationTests/package.json`. All dogus are tested;
the build fails at the end if at least one failed, and a summary lists passed, skipped and failed dogus.

- doguRepos         # per dogu overrides: ["premium/foo": [repo: "...", credentialsId: "...", ref: "...", cypressImage: "...", skip: true]]
- gitCredentialsId  # credentials for all repos without their own credentialsId
- excludeDogus      # dogus not to test, e.g. the dogu built in this pipeline
- cypressConfig     # config for every cypress run, e.g. [timeoutInMinutes: 30]

#### Logs and cleanup on failure

If `setup()`, `upgrade()` or `runBlueprintIntegrationTests()` fails or the build is aborted, `MNBlueprintEcoSystem`

1. prints the state of the cluster and archives the logs as build artifacts,
2. deletes the Coder workspace,
3. rethrows the original error, so the build fails with the real reason.

Integration tests are run for all dogus first; the workspace is only deleted afterwards.

Other steps, such as `build()`, `verify()` or your own `sh` steps, are only covered inside `cleanupOnFailure`.
Successful builds still need `destroy()`:

```groovy
try {
    ecoSystem.cleanupOnFailure {
        ecoSystem.setup([...])
        ecoSystem.upgrade([...])
        ecoSystem.runBlueprintIntegrationTests()
        sh "my own checks"
    }
} finally {
    ecoSystem.destroy() // deletes the workspace of a successful build, does nothing if it is already deleted
}
```

The artifacts are in `mn-failure-logs/<workspace>/`:

| File | Content |
|---|---|
| `coder-workspace.log` | Status of the Coder workspace |
| `cluster-summary.log` | Blueprint conditions, dogus, components, pods and latest warning events (also printed in the console) |
| `cluster-details.log` | Nodes, PVCs, conditions, all events, descriptions and logs of pods that are not ready or restarted, operator logs |
| `helm.log` | Helm releases and their history, only if helm is installed on the Jenkins agent, e.g. by `upgrade()` |

`collectLogs()` can also be called directly to archive the same files without deleting anything.

Good to know:
- Reused workspaces (`clustername`) are never deleted, only their logs are archived.
- With `keepWorkspaceOnFailure: true`, a failed workspace is kept, and `destroy()` does not delete it either. Delete it manually in Coder.
- Do not continue the pipeline after catching such an error: the cluster is gone.
- Collecting logs is best effort and limited to 10 minutes. There are no cluster logs if the cluster was never created, or if the workspace has already been stopped (Coder stops it after 1 hour).
- Kubernetes Secrets and the specs of blueprint, dogus and components are not archived. Pod logs and descriptions can still contain sensitive values, and everyone with access to the build can read them.
- Coder cannot delete a workspace while it is still being created. `destroy()` waits up to 30 minutes for that, so do not call it inside a short `timeout`.
- If the workspace cannot be deleted, the console shows a warning with its name. If the Jenkins agent itself is lost, no cleanup runs. Delete the workspace manually in both cases.

### Cypress

#### Get Started

```groovy
Cypress cy = new Cypress(script, LinkedHashMap<Object, Object> config)
```

#### The Configuration and their default values

```
# Name of the image to use for the integration tests.
cypressImage         : "cypress/included:7.1.0",

# Determines whether videos should be recorded
enableVideo: true,

# Determines whether scrshots should be taken when a test fails
enableScreenshots: true,

# Determines the timeout for the integration tests stage in jenkins
timeoutInMinutes: 15,

# Additional docker argument
additionalDockerArgs: "",

# Additional cypress argument
additionalCypressArgs: "",

# Extra --env values to pass to cypress
additionalCypressEnv: [:]

# Subdirectory prefix for archived videos/screenshots
artifactPathPrefix: ""
```

#### Example

```groovy
Cypress cy = new Cypress(script, [additionalCypressEnv: [TAGS: "not @ignore"]])
Cypress cy = new Cypress(script, [artifactPathPrefix: "classic"])
```

#### Functions

- runIntegrationtests(EcoSystem ecoSystem) | Runs the integration tests
- archiveVideosAndScreenshots() | Archives the artifacts after the run has finished.
- preTestWork() | Should be executed before running the tests. Cleans the video, report, and screenshot folders.
- upgradeCypressConfiguration() | Updates the cypress.json with the currently set admin group.

### Webhook

Announces a release in a Google Chat space via an incoming webhook.

```groovy
new Webhook(this).notifyRelease()                                               // dogu repo, SOS channel
new Webhook(this).notifyRelease(name: "base-alpine", version: imageVersion)     // e.g. base images without dogu.json
new Webhook(this).notifyRelease(webhookCredentialsId: "my-team-webhook-url")    // secret text holding the webhook URL
```

Defaults: the name comes from `dogu.json` (or the repository name if there is none), the version from the
branch name (`release/v2.5.0-2` -> `v2.5.0-2`), the changelog link from the git remote.
A failed post marks the build unstable.

### Samples

#### Sample Pipeline Script

This example shows the usage of Ecosystem, Webhook, lintDockerfile and shellcheck (based on cloudogu/ldap jenkinsfile)

```groovy
#!groovy
@Library(['github.com/cloudogu/ces-build-lib@6.1.1', 'github.com/cloudogu/dogu-build-lib@v5.0.0'])
import com.cloudogu.ces.cesbuildlib.*
import com.cloudogu.ces.dogubuildlib.*

node('docker') {
    stage('Checkout') {
        checkout scm
    }

    stage('Lint') {
        lintDockerfile()
    }

    stage('Shellcheck') {
        shellCheck()
    }
}
node('vagrant') {

    timestamps {
        properties([
                // Keep only the last x builds to preserve space
                buildDiscarder(logRotator(numToKeepStr: '10')),
                // Don't run concurrent builds for a branch, because they use the same workspace directory
                disableConcurrentBuilds()
        ])

        EcoSystem ecoSystem = new EcoSystem(this, "gcloud-ces-operations-internal-packer", "jenkins-gcloud-ces-operations-internal")


        try {

            stage('Provision') {
                ecoSystem.provision("/dogu")
            }

            stage('Setup') {
                ecoSystem.loginBackend('cesmarvin-setup')
                ecoSystem.setup()
            }

            stage('Build') {
                ecoSystem.build("/dogu")
            }

            stage('Verify') {
                ecoSystem.verify("/dogu")
            }

            if (new GitFlow(this, new Git(this)).isReleaseBranch()) {
                // ... finish the release and push the dogu first, then:
                stage('Notify Webhook') {
                    new Webhook(this).notifyRelease()
                }
            }

        } finally {
            stage('Clean') {
                ecoSystem.destroy()
            }
        }
    }
}
```

See [ces-build-lib](https://github.com/cloudogu/ces-build-lib) for further functions

Icon based on: https://www.kissclipart.com/construction-helmet-icon-clipart-hard-hats-helmet-nv6hoi/ (Creative Commons)

---

## What is the Cloudogu EcoSystem?
The Cloudogu EcoSystem is an open platform, which lets you choose how and where your team creates great software. Each service or tool is delivered as a Dogu, a Docker container. Each Dogu can easily be integrated in your environment just by pulling it from our registry.

We have a growing number of ready-to-use Dogus, e.g. SCM-Manager, Jenkins, Nexus Repository, SonarQube, Redmine and many more. Every Dogu can be tailored to your specific needs. Take advantage of a central authentication service, a dynamic navigation, that lets you easily switch between the web UIs and a smart configuration magic, which automatically detects and responds to dependencies between Dogus.

The Cloudogu EcoSystem is open source and it runs either on-premises or in the cloud. The Cloudogu EcoSystem is developed by Cloudogu GmbH under [AGPL-3.0-only](https://spdx.org/licenses/AGPL-3.0-only.html).

## License
Copyright © 2020 - present Cloudogu GmbH
This program is free software: you can redistribute it and/or modify it under the terms of the GNU Affero General Public License as published by the Free Software Foundation, version 3.
This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.
You should have received a copy of the GNU Affero General Public License along with this program. If not, see https://www.gnu.org/licenses/.
See [LICENSE](LICENSE) for details.


---
MADE WITH :heart:&nbsp;FOR DEV ADDICTS. [Legal notice / Imprint](https://cloudogu.com/rechtliches/impressum)
