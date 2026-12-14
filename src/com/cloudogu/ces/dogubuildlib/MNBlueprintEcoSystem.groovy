package com.cloudogu.ces.dogubuildlib

import com.cloudbees.groovy.cps.NonCPS
import groovy.json.JsonSlurperClassic

/**
 * Multinode ecosystem set up from a fixed blueprint with pinned versions of ecosystem-core and the operator CRDs.
 *
 * Differences to MultiNodeEcoSystem:
 * - The workspace is created from the Coder template "k8s-ces-cluster-with-blueprint" instead of "k8s-ces-cluster".
 *   It has the same parameters, and additionally creates the ConfigMap and Secret "blueprint-config" that the ITZ
 *   blueprint references, before the blueprint is applied.
 * - setup() requires a blueprint and the versions of ecosystem-core, the component-operator CRD and the
 *   blueprint-operator CRD, and passes the blueprint to the Coder template. "Necessary dogus" and
 *   "Additional dogus" are left empty, so all dogus come from the blueprint.
 * - The ecosystem-core chart is taken from the ITZ chart namespace "k8s-itz" instead of "k8s".
 *   The CRDs still come from "k8s". The blueprint passed is expected to be the ITZ one.
 * - setup() fails fast if a reused workspace (clustername) does not exist.
 * - setup() creates the StorageClass "longhorn-simple" on the GKE test cluster, because the ITZ chart uses it for
 *   monitoring and support-archive volumes. It is backed by GKE persistent disks.
 * - setup() applies ConfigMaps after the ecosystem is installed.
 * - setup() waits until every component is healthy and fails the build otherwise, because the blueprint's
 *   EcosystemHealthy condition only covers dogus.
 * - runBlueprintIntegrationTests() runs the Cypress integration tests of every installed dogu that has some.
 *
 * Limits of the Coder template (k8s-ces-cluster), which this class cannot change:
 * - With a blueprint, the template ignores "Necessary dogus" and "Additional dogus", so additionalDogus has no effect.
 * - The template always adds official/cas, official/ldap and official/postfix with version "latest",
 *   overriding versions or "absent" set for them in the blueprint.
 * - ConfigMaps can only be applied after ecosystem-core and the blueprint are installed.
 */
class MNBlueprintEcoSystem extends MultiNodeEcoSystem {

    static final String CODER_URL = "https://coder.cloudogu.com"
    static final String CODER_WORKSPACE_OWNER = "team-ces"
    static final String DEFAULT_CYPRESS_IMAGE = "cypress/included:7.1.0"
    static final String CONFIG_MAP_DIR = ".mn-blueprint"
    static final String BP_CODER_WORKSPACE_PREFIX = "test-bp-"
    static final String BP_CODER_TEMPLATE = "k8s-ces-cluster-with-blueprint"
    /**
     * OCI namespace of the ITZ ecosystem-core chart, passed to the Coder template as "Ecosystem-Core Chart Namespace".
     * The chart there depends on the regular ecosystem-core chart from "k8s", so versionEcosystemCore must be the
     * version of the chart in this namespace. MultiNodeEcoSystem keeps using "k8s".
     */
    static final String ITZ_ECOSYSTEM_CORE_CHART_NAMESPACE = "k8s-itz"
    /**
     * StorageClass referenced by the ITZ ecosystem-core values (YAML anchor &storageClassName), which cannot be
     * overridden through the Coder template. It is created on the test cluster with the GKE disk provisioner.
     */
    static final String ITZ_STORAGE_CLASS = "longhorn-simple"
    static final int DEFAULT_COMPONENT_HEALTH_TIMEOUT_MINUTES = 15
    static final int COMPONENT_HEALTH_POLL_SECONDS = 10

    /** Blueprint YAML passed to the Coder template. */
    String blueprintYaml = ""

    MNBlueprintEcoSystem(Object script, String gcloudCredentials, String coderCredentials, String clusterSuffix = "") {
        super(script, gcloudCredentials, coderCredentials, clusterSuffix)
        // The parent constructor already built "test-mn-..." before fields of this class exist,
        // so redeclaring MN_CODER_WORKSPACE here would not change the name: rebuild it instead.
        String workspace = BP_CODER_WORKSPACE_PREFIX + clusterSuffix + CODER_SUFFIX
        MN_CODER_WORKSPACE = workspace.substring(0, Math.min(32, workspace.length()))
        coder_workspace = MN_CODER_WORKSPACE
        MN_CODER_TEMPLATE = BP_CODER_TEMPLATE
    }

    /**
     * Creates the ecosystem from the blueprint.
     *
     * Required config:
     * - blueprintFile or blueprint: path to a blueprint/v3 YAML file in the workspace, or its YAML content
     * - versionEcosystemCore, versionK8SComponentOperatorCrd, versionK8SBlueprintOperatorCrd
     *
     * Optional config:
     * - configMaps: [name: [key: value]] applied after setup
     * - configMapFiles: list of manifest files in the workspace applied after setup
     * - componentHealthTimeoutMinutes: how long to wait for all components to be healthy, default 15
     * - everything MultiNodeEcoSystem.setup() accepts
     */
    @Override
    void setup(config = [:]) {
        validateSetupConfig(config)
        blueprintYaml = readBlueprint(config)

        if (config.additionalDogus) {
            script.echo "WARNING: additionalDogus ${config.additionalDogus} are ignored by the Coder template when a blueprint is passed. Add them to the blueprint instead."
        }
        if (config.clustername) {
            script.echo "WARNING: Reusing workspace '${config.clustername}'. The blueprint and versions are not applied to an existing workspace."
            ensureWorkspaceExists(config.clustername as String)
        }

        super.setup(config)

        applyItzStorageClass()
        applyConfigMaps(config)
        waitForComponentsHealthy((config.componentHealthTimeoutMinutes ?: DEFAULT_COMPONENT_HEALTH_TIMEOUT_MINUTES) as int)
    }

    /**
     * Writes the parameter file like MultiNodeEcoSystem, then sets the blueprint in it, switches the ecosystem-core
     * chart to the ITZ namespace and empties the dogu lists, so all dogus come from the blueprint.
     */
    @Override
    void createMNParameter(config = [:]) {
        super.createMNParameter(config)

        def data = script.readYaml(file: MN_PARAMETER_FILE)
        data['Blueprint'] = blueprintYaml
        data['Ecosystem-Core Chart Namespace'] = ITZ_ECOSYSTEM_CORE_CHART_NAMESPACE
        data['Necessary dogus'] = []
        data['Additional dogus'] = []
        script.writeYaml(file: MN_PARAMETER_FILE, data: data, overwrite: true)
        script.echo "Blueprint set in ${MN_PARAMETER_FILE}, dogus are taken from the blueprint only"
    }

    /**
     * Runs the Cypress integration tests of every dogu installed in the cluster, each from its own git repo
     * at the tag of the installed version.
     *
     * Dogus without integrationTests/cypress.config.* are skipped. All dogus are tested, then the build fails
     * if at least one of them failed.
     *
     * Config:
     * - doguRepos: per dogu overrides, e.g. ["premium/foo": [repo: "...", credentialsId: "...", ref: "...",
     *   cypressImage: "...", skip: true]]. Default repo: https://github.com/cloudogu/<name>.git, default ref: refs/tags/v<version>
     * - gitCredentialsId: credentials for all repos without their own credentialsId
     * - excludeDogus: full dogu names not to test, e.g. the dogu built in this pipeline
     * - cypressConfig: config passed to every runCypressIntegrationTests() call, e.g. [timeoutInMinutes: 30]
     */
    void runBlueprintIntegrationTests(config = [:]) {
        Map doguRepos = config.doguRepos ?: [:]
        List excludeDogus = config.excludeDogus ?: []
        Map cypressConfig = config.cypressConfig ?: [:]

        List<Map> dogus = getInstalledDogus()
        List<String> passed = []
        List<String> failed = []
        List<String> skipped = []

        for (int i = 0; i < dogus.size(); i++) {
            Map dogu = dogus[i]
            String fullName = dogu.name
            Map override = (doguRepos[fullName] ?: [:]) as Map

            if (excludeDogus.contains(fullName) || override.skip) {
                skipped << "${fullName} (excluded)".toString()
                continue
            }

            String result = "failed"
            script.catchError(buildResult: 'FAILURE', stageResult: 'FAILURE', catchInterruptions: false) {
                result = testDogu(dogu, override, config.gitCredentialsId as String, cypressConfig)
            }

            if (result == "passed") {
                passed << "${fullName}:${dogu.version}".toString()
            } else if (result.startsWith("skipped")) {
                skipped << "${fullName} (${result.substring('skipped: '.length())})".toString()
            } else {
                failed << "${fullName}:${dogu.version}".toString()
            }
        }

        script.echo summary(passed, skipped, failed)
        if (!failed.isEmpty()) {
            script.error "Integration tests failed for: ${failed.join(', ')}"
        }
    }

    /**
     * Checks out the dogu's repo into it-<name> and runs its integration tests there.
     * Returns "passed" or "skipped: <reason>"; a failed checkout or test throws.
     */
    String testDogu(Map dogu, Map override, String gitCredentialsId, Map cypressConfig) {
        String simpleName = simpleDoguName(dogu.name as String)
        String repo = override.repo ?: "https://github.com/cloudogu/${simpleName}.git"
        String ref = override.ref ?: "refs/tags/v${dogu.version}"
        String credentialsId = override.credentialsId ?: gitCredentialsId

        String result = "passed"
        script.dir("it-${simpleName}") {
            script.echo "Testing ${dogu.name}:${dogu.version} from ${repo} (${ref})"

            def remote = [url: repo]
            if (credentialsId) {
                remote.credentialsId = credentialsId
            }
            script.checkout([$class: 'GitSCM', branches: [[name: ref]], userRemoteConfigs: [remote]])

            String skipReason = checkTestsSupported()
            if (skipReason) {
                script.echo "Skipping ${dogu.name}: ${skipReason}"
                result = "skipped: ${skipReason}".toString()
                return
            }

            String image = override.cypressImage ?: cypressImageFromPackageJson()
            Map runConfig = [:]
            runConfig << cypressConfig
            runConfig << [cypressImage: image, artifactPathPrefix: simpleName]
            runCypressIntegrationTests(runConfig)
        }
        return result
    }

    /**
     * Returns null if the checked out repo has tests in the supported format, otherwise the reason to skip it.
     */
    String checkTestsSupported() {
        if (!script.fileExists('integrationTests')) {
            return "no integration tests"
        }
        if (script.findFiles(glob: 'integrationTests/cypress.config.*').length > 0) {
            return null
        }
        if (script.fileExists('integrationTests/cypress.json')) {
            return "cypress.json is not supported, only cypress.config.*"
        }
        return "no cypress config"
    }

    /**
     * Derives the cypress/included image from the cypress version in integrationTests/package.json.
     */
    String cypressImageFromPackageJson() {
        String packageJson = 'integrationTests/package.json'
        if (!script.fileExists(packageJson)) {
            return DEFAULT_CYPRESS_IMAGE
        }
        String version = cypressVersion(script.readFile(file: packageJson) as String)
        return version ? "cypress/included:${version}" : DEFAULT_CYPRESS_IMAGE
    }

    /**
     * Reads name and version of all Dogu CRs in the ecosystem namespace.
     */
    List<Map> getInstalledDogus() {
        String json = script.sh(returnStdout: true, script: "kubectl get dogus --namespace=${currentConfig.namespace} -o json")
        return parseDogus(json)
    }

    void ensureWorkspaceExists(String workspace) {
        String status = ""
        script.withCredentials([script.string(credentialsId: "${this.coderCredentials}", variable: 'token')]) {
            // Single quotes for the token part: the shell resolves $token, so it never ends up in the command text
            status = script.sh(returnStdout: true,
                    script: 'curl -s -o /dev/null -w "%{http_code}" -H "Coder-Session-Token: $token" ' +
                            "'${CODER_URL}/api/v2/users/${CODER_WORKSPACE_OWNER}/workspace/${workspace}'").trim()
        }
        if (status == "404") {
            script.error "Coder workspace '${CODER_WORKSPACE_OWNER}/${workspace}' does not exist"
        }
        if (status != "200") {
            script.error "Could not check Coder workspace '${CODER_WORKSPACE_OWNER}/${workspace}': HTTP ${status}"
        }
    }

    /**
     * Creates the StorageClass used by the ITZ chart. PVCs already waiting for it are provisioned once it exists.
     * kubectl apply keeps this idempotent for reused workspaces.
     */
    void applyItzStorageClass() {
        String file = "${CONFIG_MAP_DIR}/storageclass-${ITZ_STORAGE_CLASS}.yaml"
        script.writeYaml(file: file, data: itzStorageClassManifest(), overwrite: true)
        script.sh "kubectl apply -f ${file}"
    }

    /**
     * Waits until every Component CR in the ecosystem namespace has health "available".
     * Runs after the StorageClass and the ConfigMaps exist, since components waiting for them cannot become healthy
     * before. Fails the build with the unhealthy components after the timeout.
     */
    void waitForComponentsHealthy(int timeoutMinutes) {
        int attempts = Math.max(1, (int) (timeoutMinutes * 60 / COMPONENT_HEALTH_POLL_SECONDS))
        List<String> unhealthy = []
        for (int i = 0; i < attempts; i++) {
            List<Map> components = getComponents()
            unhealthy = unhealthyComponents(components)
            if (!components.isEmpty() && unhealthy.isEmpty()) {
                script.echo "All ${components.size()} components are healthy"
                return
            }
            String waitingFor = components.isEmpty() ? "no components found yet" : unhealthy.join(', ')
            script.echo "Components not healthy yet, waiting ${COMPONENT_HEALTH_POLL_SECONDS} seconds: ${waitingFor}"
            // Jenkins "sleep" step. The Map form is required: with a number, Groovy's built-in sleep(long ms) wins.
            //noinspection UnnecessaryQualifiedReference,GroovyAssignabilityCheck
            script.sleep(time: COMPONENT_HEALTH_POLL_SECONDS, unit: 'SECONDS')
        }
        String failed = unhealthy.isEmpty() ? "no components found" : unhealthy.join(', ')
        script.error "Components not healthy after ${timeoutMinutes} minutes: ${failed}"
    }

    /**
     * Reads name, health and status of all Component CRs in the ecosystem namespace.
     */
    List<Map> getComponents() {
        String json = script.sh(returnStdout: true, script: "kubectl get components --namespace=${currentConfig.namespace} -o json")
        return parseComponents(json)
    }

    void applyConfigMaps(config) {
        Map<String, Object> configMaps = (config.configMaps ?: [:]) as Map<String, Object>
        List configMapFiles = config.configMapFiles ?: []
        String namespace = currentConfig.namespace

        List<String> names = new ArrayList<String>(configMaps.keySet())
        for (int i = 0; i < names.size(); i++) {
            String name = names[i]
            String file = "${CONFIG_MAP_DIR}/configmap-${name}.yaml"
            script.writeYaml(file: file, data: configMapManifest(name, namespace, configMaps[name] as Map), overwrite: true)
            script.sh "kubectl apply --namespace=${namespace} -f ${file}"
        }
        for (int i = 0; i < configMapFiles.size(); i++) {
            script.sh "kubectl apply --namespace=${namespace} -f ${configMapFiles[i]}"
        }
    }

    void validateSetupConfig(config) {
        List<String> missing = []
        if (!config.blueprintFile && !config.blueprint) {
            missing << "blueprintFile or blueprint"
        }
        List<String> versionKeys = ["versionEcosystemCore", "versionK8SComponentOperatorCrd", "versionK8SBlueprintOperatorCrd"]
        for (int i = 0; i < versionKeys.size(); i++) {
            if (!config[versionKeys[i]]) {
                missing << versionKeys[i]
            }
        }
        if (!missing.isEmpty()) {
            script.error "MNBlueprintEcoSystem.setup() requires: ${missing.join(', ')}"
        }
    }

    String readBlueprint(config) {
        String yaml = config.blueprintFile ? script.readFile(file: config.blueprintFile) : config.blueprint
        def parsed = script.readYaml(text: yaml)
        if (!(parsed instanceof Map) || !parsed.spec) {
            script.error "The blueprint is not a valid blueprint: 'spec' is missing"
        }
        return yaml
    }

    @NonCPS
    static List<Map> parseComponents(String json) {
        def parsed = new JsonSlurperClassic().parseText(json)
        List<Map> components = []
        parsed.items.each { item ->
            components << [name  : item.metadata?.name as String,
                           health: (item.status?.health ?: "") as String,
                           status: (item.status?.status ?: "") as String]
        }
        return components.sort { it.name }
    }

    /**
     * Returns "name (health: x, status: y)" for every component whose health is not "available".
     */
    @NonCPS
    static List<String> unhealthyComponents(List<Map> components) {
        return components.findAll { it.health != "available" }.collect {
            "${it.name} (health: ${it.health ?: 'pending'}, status: ${it.status ?: '-'})".toString()
        }
    }

    @NonCPS
    static List<Map> parseDogus(String json) {
        def parsed = new JsonSlurperClassic().parseText(json)
        List<Map> dogus = []
        parsed.items.each { item ->
            if (item.spec?.name && item.spec?.version) {
                dogus << [name: item.spec.name as String, version: item.spec.version as String]
            }
        }
        return dogus.sort { it.name }
    }

    /**
     * Returns the exact cypress version from a package.json ("^13.6.0" -> "13.6.0"), or null.
     */
    @NonCPS
    static String cypressVersion(String packageJson) {
        def parsed = new JsonSlurperClassic().parseText(packageJson)
        String version = parsed.devDependencies?.cypress ?: parsed.dependencies?.cypress
        if (!version) {
            return null
        }
        version = version.replaceFirst(/^[\^~=v\s]+/, "")
        return version ==~ /^\d+\.\d+\.\d+$/ ? version : null
    }

    @NonCPS
    static String simpleDoguName(String fullName) {
        return fullName.contains("/") ? fullName.split("/")[1] : fullName
    }

    @NonCPS
    static Map itzStorageClassManifest() {
        return [apiVersion          : "storage.k8s.io/v1",
                kind                : "StorageClass",
                metadata            : [name: ITZ_STORAGE_CLASS],
                provisioner         : "pd.csi.storage.gke.io",
                parameters          : [type: "pd-balanced"],
                volumeBindingMode   : "WaitForFirstConsumer",
                allowVolumeExpansion: true,
                reclaimPolicy       : "Delete"]
    }

    @NonCPS
    static Map configMapManifest(String name, String namespace, Map data) {
        Map stringData = [:]
        data.each { k, v -> stringData[k as String] = v as String }
        return [apiVersion: "v1", kind: "ConfigMap", metadata: [name: name, namespace: namespace], data: stringData]
    }

    @NonCPS
    static String summary(List<String> passed, List<String> skipped, List<String> failed) {
        return """Integration test summary:
  passed  (${passed.size()}): ${passed.join(', ') ?: '-'}
  skipped (${skipped.size()}): ${skipped.join(', ') ?: '-'}
  failed  (${failed.size()}): ${failed.join(', ') ?: '-'}"""
    }
}
