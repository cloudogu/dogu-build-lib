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
 * - setup() can disable components of ecosystem-core (disabledComponents), e.g. ones that cannot run on the test cluster.
 *   The Coder template cannot do it for the ITZ chart (see removeDisabledComponents()), so setup() removes them after the
 *   installation and upgrade() keeps them disabled.
 * - setup() waits until every component is healthy and fails the build otherwise, because the blueprint's
 *   EcosystemHealthy condition only covers dogus.
 * - runBlueprintIntegrationTests() runs the Cypress integration tests of every installed dogu that has some.
 * - upgrade() upgrades the operator CRDs, ecosystem-core and the blueprint of the running ecosystem.
 * - If setup(), upgrade() or runBlueprintIntegrationTests() fails, the logs of the workspace are archived and the
 *   workspace is deleted. cleanupOnFailure() does the same for any other pipeline steps.
 * - If one of them fails, failureReason says in which step, e.g. whether "coder create" failed while creating the GKE
 *   cluster, installing ecosystem-core or verifying the blueprint, see diagnoseWorkspaceState().
 *
 * Limits of the Coder template (k8s-ces-cluster), which this class cannot change:
 * - With a blueprint, the template ignores "Necessary dogus" and "Additional dogus", so additionalDogus has no effect.
 * - The template always adds official/cas, official/ldap and official/postfix with version "latest",
 *   overriding versions or "absent" set for them in the blueprint.
 * - ConfigMaps can only be applied after ecosystem-core and the blueprint are installed.
 */
//TODO: Build a new blueprint ecosystem on K3d (see K3d in ces-build-lib) instead of a Coder workspace on GKE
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
    static final int DEFAULT_UPGRADE_TIMEOUT_MINUTES = 30
    /** Directory in the Jenkins workspace for the logs of failed Coder workspaces, archived as build artifacts. */
    static final String LOG_DIR = "mn-failure-logs"
    static final int LOG_TIMEOUT_MINUTES = 10
    static final int ACTIVE_BUILD_TIMEOUT_MINUTES = 30
    static final String HELM_REGISTRY = "registry.cloudogu.com"
    /** Credentials for registry.cloudogu.com, the same ones MultiNodeEcoSystem uses for docker login. */
    static final String HELM_REGISTRY_CREDENTIALS = "cesmarvin-setup"
    /** OCI namespace of the CRD charts and of the regular ecosystem-core chart. */
    static final String K8S_CHART_NAMESPACE = "k8s"
    /** Helm release names, as created by the ces-module of the Coder template. */
    static final String ECOSYSTEM_CORE_RELEASE = "ecosystem-core"
    /**
     * Step of "coder create". The Coder template creates the GKE cluster, installs ecosystem-core and waits until the
     * blueprint is ready, all in one "terraform apply": handleFailure() finds out from the cluster which of them failed.
     */
    static final String STEP_CREATE_WORKSPACE = "create the Coder workspace (GKE cluster, ecosystem-core installation, blueprint verification)"
    /** Longest blueprint condition message put into failureReason. */
    static final int MAX_DIAGNOSIS_MESSAGE_LENGTH = 500
    static final String COMPONENT_OPERATOR_CRD_RELEASE = "k8s-component-operator-crd"
    static final String BLUEPRINT_OPERATOR_CRD_RELEASE = "k8s-blueprint-operator-crd"

    /** Blueprint YAML passed to the Coder template. */
    String blueprintYaml = ""

    /** Keeps the workspace if something fails, to debug it. Set by setup(). */
    boolean keepWorkspaceOnFailure = false
    /**
     * Names of the components of setup config disabledComponents, without helm namespace. setup() removes them,
     * waitForComponentsHealthy() ignores them and upgrade() keeps them disabled. Set by setup().
     */
    List<String> removedComponents = []
    /** True if setup() uses an existing workspace (clustername), which is never deleted. */
    boolean workspaceReused = false
    /** True once a failed workspace is kept because of keepWorkspaceOnFailure. */
    boolean workspaceKept = false
    /** Last error handled by handleFailure(), so nested cleanupOnFailure() calls handle it only once. */
    Throwable handledError
    /** Step setup(), upgrade() or runBlueprintIntegrationTests() is in, see beginStep(). */
    String currentStep = ""
    /**
     * Why the last setup(), upgrade(), runBlueprintIntegrationTests() or cleanupOnFailure() failed: the phase, the step
     * and the error. Empty if it did not fail. Set before the error is rethrown, so the pipeline can report it.
     */
    String failureReason = ""

    MNBlueprintEcoSystem(Object script, String gcloudCredentials, String coderCredentials, String clusterSuffix = "") {
        super(script, gcloudCredentials, coderCredentials, clusterSuffix)
        // The parent constructor already built "test-mn-..." before fields of this class exist,
        // so redeclaring MN_CODER_WORKSPACE here would not change the name: rebuild it instead.
        String workspace = BP_CODER_WORKSPACE_PREFIX + clusterSuffix + CODER_SUFFIX
        workspace = workspace.substring(0, Math.min(32, workspace.length()))
        // Call the setters explicitly: on Jenkins, assigning inherited properties in a constructor writes to the
        // parent's private backing fields directly and fails with an IllegalAccessError.
        setMN_CODER_WORKSPACE(workspace)
        setCoder_workspace(workspace)
        setMN_CODER_TEMPLATE(BP_CODER_TEMPLATE)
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
     * - disabledComponents: components of ecosystem-core not to install, as "<helm namespace>/<name>",
     *   e.g. ["k8s/k8s-jenkins-agent-integration"]. Added to the "Disabled components" of the Coder template, and
     *   removed after the installation, see removeDisabledComponents().
     * - keepWorkspaceOnFailure: do not delete the workspace if something fails, default false
     * - everything MultiNodeEcoSystem.setup() accepts
     *
     * If it fails, the logs are archived and the workspace is deleted, see cleanupOnFailure().
     */
    @Override
    void setup(config = [:]) {
        cleanupOnFailure("setup") {
            setupFromBlueprint(config)
        }
    }

    /** Does the work of setup(). Separate method, because super.setup() cannot be called in a closure on Jenkins. */
    void setupFromBlueprint(config) {
        keepWorkspaceOnFailure = config.keepWorkspaceOnFailure ? true : false
        beginStep("validate the setup config")
        validateSetupConfig(config)
        removedComponents = componentNames(config.disabledComponents as List)
        blueprintYaml = readBlueprint(config)

        if (config.additionalDogus) {
            script.echo "WARNING: additionalDogus ${config.additionalDogus} are ignored by the Coder template when a blueprint is passed. Add them to the blueprint instead."
        }
        if (config.clustername) {
            beginStep("check the reused workspace '${config.clustername}'")
            script.echo "WARNING: Reusing workspace '${config.clustername}'. The blueprint and versions are not applied to an existing workspace."
            ensureWorkspaceExists(config.clustername as String)
            setCoder_workspace(config.clustername as String)
            workspaceReused = true
            beginStep("connect to the reused workspace '${config.clustername}'")
        } else {
            beginStep(STEP_CREATE_WORKSPACE)
        }

        super.setup(config)

        beginStep("create the StorageClass ${ITZ_STORAGE_CLASS}")
        applyItzStorageClass()
        beginStep("apply the ConfigMaps")
        applyConfigMaps(config)
        if (!removedComponents.isEmpty()) {
            beginStep("remove the disabled components ${removedComponents.join(', ')}")
            removeDisabledComponents()
        }
        beginStep("wait until all ecosystem-core components are healthy")
        waitForComponentsHealthy((config.componentHealthTimeoutMinutes ?: DEFAULT_COMPONENT_HEALTH_TIMEOUT_MINUTES) as int)
        currentStep = ""
    }

    /** Remembers the step for failureReason and prints it, so the log shows where a failure happened. */
    void beginStep(String step) {
        currentStep = step
        script.echo "MNBlueprintEcoSystem: ${step}"
    }

    /**
     * Writes the parameter file like MultiNodeEcoSystem, then sets the blueprint in it, switches the ecosystem-core
     * chart to the ITZ namespace, enables backup and empties the dogu lists, so all dogus come from the blueprint.
     */
    @Override
    void createMNParameter(config = [:]) {
        super.createMNParameter(config)

        def data = script.readYaml(file: MN_PARAMETER_FILE)
        data['Blueprint'] = blueprintYaml
        data['Ecosystem-Core Chart Namespace'] = ITZ_ECOSYSTEM_CORE_CHART_NAMESPACE
        // The ITZ chart always installs Velero, whatever this flag says. The template only creates the Secret Velero
        // mounts ("velero-backup-target") if it is set, and without the Secret the Velero pod never starts.
        data['Enable Backup'] = true
        data['Necessary dogus'] = []
        data['Additional dogus'] = []
        data['Disabled components'] = disabledComponents(data['Disabled components'] as List, config.disabledComponents as List)
        script.writeYaml(file: MN_PARAMETER_FILE, data: data, overwrite: true)
        script.echo "Blueprint set in ${MN_PARAMETER_FILE}, dogus are taken from the blueprint only"

        if (!config.clustername) {
            // MultiNodeEcoSystem.setup() runs "coder create" right after this, but only sets the flag once the blueprint
            // is healthy. Set it now, so a workspace that fails before that is deleted too.
            setMnWorkspaceCreated(true)
        }
    }

    /**
     * Deletes the Component CRs of removedComponents, so the component operator uninstalls them.
     *
     * The Coder template passes "Disabled components" to the ces-module of k8s-ecosystem, which writes them to the top
     * level of the ecosystem-core values ("components:"). The ITZ chart wraps the ecosystem-core chart, which only gets
     * values below "ecosystem-core:", so it installs them anyway. The ces-module has no option for other values.
     * Helm only creates the CRs again on the next "helm upgrade", which upgrade() runs with them disabled.
     * Does not wait for the deletion: waitForComponentsHealthy() ignores them.
     */
    void removeDisabledComponents() {
        for (int i = 0; i < removedComponents.size(); i++) {
            script.sh "kubectl delete component ${removedComponents[i]} --namespace=${currentConfig.namespace} --ignore-not-found --wait=false"
        }
    }

    /**
     * The names of the components, without helm namespace: "k8s/k8s-jenkins-agent-integration" becomes
     * "k8s-jenkins-agent-integration". Fails on names that are not valid Kubernetes names, since they end up in shell
     * commands.
     */
    @NonCPS
    static List<String> componentNames(List components) {
        List<String> names = []
        for (def component : (components ?: [])) {
            String name = (component as String).tokenize('/').last()
            if (!(name ==~ /[a-z0-9]([a-z0-9-]*[a-z0-9])?/)) {
                throw new IllegalArgumentException("Invalid component in disabledComponents: '${component}'".toString())
            }
            if (!names.contains(name)) {
                names << name
            }
        }
        return names
    }

    /** helm arguments that keep the components disabled in the ecosystem-core chart wrapped by the ITZ chart. */
    @NonCPS
    static String disabledComponentArgs(List<String> names) {
        return (names ?: []).collect { " --set ecosystem-core.components.${it}.disabled=true" }.join("")
    }

    /**
     * The template's disabled components (e.g. k8s/k8s-ces-control) plus the given ones, without duplicates.
     */
    @NonCPS
    static List<String> disabledComponents(List templateDefaults, List additional) {
        List<String> result = []
        for (def component : (templateDefaults ?: []) + (additional ?: [])) {
            String name = component as String
            if (name && !result.contains(name)) {
                result << name
            }
        }
        return result
    }

    /**
     * Runs the body. If it fails or the build is aborted, archives the logs of the workspace, deletes the workspace
     * and rethrows the original error.
     *
     * setup(), upgrade() and runBlueprintIntegrationTests() already do this on their own. Use it in the pipeline for
     * everything else, e.g. build(), verify() or own steps. Nested calls handle the same error only once.
     * The workspace of a successful build is not deleted, that is still up to destroy().
     */
    void cleanupOnFailure(String phase = "pipeline", Closure body) {
        failureReason = ""
        try {
            body.call()
        } catch (Throwable error) {
            handleFailure(phase, error)
            throw error
        }
    }

    /**
     * Collects the logs and deletes the workspace. Never throws, so the original error stays the reason of the failure.
     * Reused workspaces (clustername) are never deleted, new ones are kept with keepWorkspaceOnFailure.
     */
    void handleFailure(String phase, Throwable error) {
        // "==" instead of "is()": the Jenkins sandbox rejects is(). Throwable does not override equals(), so it still compares identity.
        if (error == handledError) {
            return
        }
        handledError = error
        boolean hasWorkspace = mnWorkspaceCreated || workspaceReused
        String diagnosis = ""
        if (hasWorkspace && currentStep == STEP_CREATE_WORKSPACE) {
            diagnosis = diagnoseWorkspace()
        }
        failureReason = describeFailure(phase, currentStep, diagnosis, error)
        script.echo "========== FAILURE: ${failureReason}"
        if (!hasWorkspace) {
            return // failed before there was a workspace, or it is already deleted
        }

        script.echo "'${phase}' failed for Coder workspace '${coder_workspace}': ${error}"
        try {
            collectLogs()
        } catch (Throwable logError) {
            script.echo "WARNING: Could not collect all logs of workspace '${coder_workspace}': ${logError}"
        }

        if (workspaceReused) {
            script.echo "Workspace '${coder_workspace}' was not created by this build and is not deleted"
            return
        }
        if (keepWorkspaceOnFailure) {
            workspaceKept = true
            script.echo "Keeping workspace '${coder_workspace}' because of keepWorkspaceOnFailure. Delete it manually in Coder."
            return
        }
        try {
            destroy()
        } catch (Throwable deleteError) {
            script.echo "WARNING: Could not delete workspace '${coder_workspace}', delete it manually in Coder: ${deleteError}"
        }
    }

    /**
     * The failure reason: phase, step, what the cluster state says about it (diagnosis, may be empty) and the error.
     */
    @NonCPS
    static String describeFailure(String phase, String step, String diagnosis, Throwable error) {
        String reason = "'${phase}' failed" + (step ? " in step '${step}'" : "")
        if (diagnosis) {
            reason += ": ${diagnosis}"
        }
        String errorText = error instanceof InterruptedException ? "aborted or timed out" : (error.message ?: error.toString())
        return "${reason}. Error: ${errorText}".toString()
    }

    /**
     * Finds out from the cluster which part of "coder create" failed, see diagnoseWorkspaceState(). Never throws.
     */
    String diagnoseWorkspace() {
        String basePath = "${CONFIG_MAP_DIR}/diagnosis"
        try {
            script.sh "mkdir -p '${CONFIG_MAP_DIR}'"
            runInWorkspace(workspaceDiagnosisScript(), basePath, 120)
            String output = script.readFile(file: "${basePath}.log".toString()) as String
            return diagnoseWorkspaceState(output, currentConfig?.namespace as String)
        } catch (InterruptedException interrupted) {
            throw interrupted
        } catch (Throwable diagnosisError) {
            return "could not find out which part failed: ${diagnosisError}"
        }
    }

    /**
     * Prints key=value lines about the cluster for diagnoseWorkspaceState(): whether it is reachable, the status of
     * the latest revision of the ecosystem-core helm release (from its helm secrets, helm itself is not needed) and
     * the conditions of the blueprint.
     */
    String workspaceDiagnosisScript() {
        return "NS='${currentConfig.namespace}'\nBLUEPRINT='${ecosystem_blueprint}'\nRELEASE='${ECOSYSTEM_CORE_RELEASE}'\n" + '''
if ! kubectl get namespace "$NS" >/dev/null 2>&1; then
  echo "cluster=unreachable"
  exit 0
fi
echo "cluster=reachable"
echo "ecosystemCore=$(kubectl get secrets -n "$NS" -l "owner=helm,name=$RELEASE" -o jsonpath='{range .items[*]}{.metadata.labels.version} {.metadata.labels.status}{"\\n"}{end}' | sort -n | tail -n 1 | cut -d' ' -f2)"
if kubectl get blueprint "$BLUEPRINT" -n "$NS" >/dev/null 2>&1; then
  echo "blueprint=$(kubectl get blueprint "$BLUEPRINT" -n "$NS" -o jsonpath='{.status.conditions[?(@.type=="EcosystemHealthy")].status} {.status.conditions[?(@.type=="Completed")].status}')"
  echo "blueprintMessage=$(kubectl get blueprint "$BLUEPRINT" -n "$NS" -o jsonpath='{range .status.conditions[?(@.status=="False")]}{.type}: {.message}; {end}' | tr '\\n' ' ')"
else
  echo "blueprint=missing"
fi
exit 0
'''
    }

    /**
     * Turns the output of workspaceDiagnosisScript() into the part of "coder create" that failed. The Coder template
     * creates the GKE cluster, then installs ecosystem-core, then waits until the blueprint is ready, so the first
     * part that is not done is the one that failed.
     */
    @NonCPS
    static String diagnoseWorkspaceState(String output, String namespace) {
        Map<String, String> values = [:]
        (output ?: "").readLines().each { String line ->
            int separator = line.indexOf('=')
            if (separator > 0) {
                values[line.substring(0, separator).trim()] = line.substring(separator + 1).trim()
            }
        }
        if (!values.cluster) {
            return "GKE cluster or Coder workspace creation failed: the workspace cannot be reached, see the 'coder create' output above"
        }
        if (values.cluster == "unreachable") {
            return "GKE cluster creation failed: the cluster or its namespace '${namespace}' cannot be reached".toString()
        }
        String ecosystemCore = values.ecosystemCore
        if (!ecosystemCore) {
            return "ecosystem-core installation failed: the helm release '${ECOSYSTEM_CORE_RELEASE}' does not exist".toString()
        }
        if (ecosystemCore != "deployed") {
            return "ecosystem-core installation failed: the helm release '${ECOSYSTEM_CORE_RELEASE}' is '${ecosystemCore}'".toString()
        }
        String blueprint = values.blueprint
        if (blueprint == "missing") {
            return "blueprint verification failed: ecosystem-core is installed, but the blueprint was not created"
        }
        if (blueprint != "True True") {
            List<String> states = (blueprint ?: "").split(" ").findAll { it } as List<String>
            String healthy = states.size() > 0 ? states[0] : "unknown"
            String completed = states.size() > 1 ? states[1] : "unknown"
            String message = values.blueprintMessage ?: ""
            if (message.length() > MAX_DIAGNOSIS_MESSAGE_LENGTH) {
                message = message.substring(0, MAX_DIAGNOSIS_MESSAGE_LENGTH) + "..."
            }
            return ("blueprint verification failed: ecosystem-core is installed, but the blueprint is not ready " +
                    "(EcosystemHealthy=${healthy}, Completed=${completed})" + (message ? ": ${message}" : "")).toString()
        }
        return "ecosystem-core is installed and the blueprint is ready, so the failure happened after the blueprint verification"
    }

    /**
     * Waits until Coder finished the active build of the workspace, since it rejects the deletion before, e.g. if the
     * Jenkins build was aborted or timed out during "coder create". Returns false if the workspace does not exist.
     */
    boolean waitUntilDeletable() {
        int attempts = (int) (ACTIVE_BUILD_TIMEOUT_MINUTES * 60 / COMPONENT_HEALTH_POLL_SECONDS)
        for (int i = 0; i < attempts; i++) {
            String status = "unknown"
            try {
                status = workspaceBuildStatus()
            } catch (InterruptedException interrupted) {
                throw interrupted
            } catch (Exception statusError) {
                script.echo "Could not read the status of workspace '${coder_workspace}', deleting it anyway: ${statusError}"
            }
            if (status == "missing") {
                return false
            }
            if (!["pending", "running", "canceling"].contains(status)) {
                return true
            }
            script.echo "Workspace '${coder_workspace}' still has an active build (${status}), waiting before deleting it"
            //noinspection UnnecessaryQualifiedReference,GroovyAssignabilityCheck
            script.sleep(time: COMPONENT_HEALTH_POLL_SECONDS, unit: 'SECONDS')
        }
        script.echo "WARNING: Workspace '${coder_workspace}' still has an active build after ${ACTIVE_BUILD_TIMEOUT_MINUTES} minutes, trying to delete it anyway"
        return true
    }

    /** Status of the latest Coder build of the workspace, "missing" if there is no workspace, or "unknown". */
    String workspaceBuildStatus() {
        String response = ""
        script.withCredentials([script.string(credentialsId: "${this.coderCredentials}", variable: 'token')]) {
            // Single quotes for the token part: the shell resolves $token, so it never ends up in the command text
            response = script.sh(returnStdout: true,
                    script: 'curl -s -w "\\n%{http_code}" -H "Coder-Session-Token: $token" ' +
                            "'${CODER_URL}/api/v2/users/${CODER_WORKSPACE_OWNER}/workspace/${coder_workspace}'")
        }
        return parseWorkspaceBuildStatus(response)
    }

    @NonCPS
    static String parseWorkspaceBuildStatus(String response) {
        String text = (response ?: "").trim()
        if (text.endsWith("404")) {
            return "missing"
        }
        if (!text.endsWith("200")) {
            return "unknown"
        }
        def workspace = new JsonSlurperClassic().parseText(text.substring(0, text.length() - 3))
        return (workspace.latest_build?.job?.status ?: "unknown") as String
    }

    /**
     * Deletes the workspace if setup() created it, after waiting for an active Coder build. Does nothing if it is already deleted, or if it is kept because of
     * keepWorkspaceOnFailure.
     */
    @Override
    void destroy() {
        if (workspaceKept) {
            script.echo "Workspace '${coder_workspace}' is kept because of keepWorkspaceOnFailure"
            return
        }
        if (!mnWorkspaceCreated) {
            return
        }
        if (waitUntilDeletable()) {
            super.destroy()
        } else {
            script.echo "Workspace '${coder_workspace}' does not exist, nothing to delete"
        }
        setMnWorkspaceCreated(false)
    }

    /**
     * Prints the state of the cluster and archives it together with details and pod logs below LOG_DIR.
     *
     * Everything is read through "coder ssh", so it also works if setup() failed before kubectl was connected.
     * Best effort: commands that fail or hang are skipped. Secrets and the specs of blueprint, dogus and components are
     * left out, since they can contain credentials.
     */
    @Override
    void collectLogs() {
        String dir = "${LOG_DIR}/${coder_workspace}"
        try {
            script.timeout(time: LOG_TIMEOUT_MINUTES, unit: 'MINUTES') {
                script.sh "rm -rf '${dir}'"
                script.sh "mkdir -p '${dir}' && timeout 30 coder ls --search '${CODER_WORKSPACE_OWNER}/${coder_workspace}' > '${dir}/coder-workspace.log' 2>&1 || true"
                runInWorkspace(clusterSummaryScript(), "${dir}/cluster-summary", 120)
                script.sh "cat '${dir}/cluster-summary.log' || true"
                runInWorkspace(clusterDetailsScript(), "${dir}/cluster-details", 300)
                script.sh helmStateCommand("${dir}/helm.log")
            }
        } finally {
            // also after a timeout, to keep what was collected until then
            script.archiveArtifacts artifacts: "${dir}/*.log", allowEmptyArchive: true
        }
    }

    /** Runs a bash script in the workspace and writes its output to <basePath>.log. Never fails. */
    void runInWorkspace(String content, String basePath, int timeoutSeconds) {
        script.writeFile(encoding: 'UTF-8', file: "${basePath}.sh".toString(), text: content)
        // base64 avoids quoting the script for two shells. A stopped workspace must not be started just for its logs.
        script.sh """
            set +x
            CODER_SSH_DISABLE_AUTOSTART=true timeout ${timeoutSeconds} coder ssh ${coder_workspace} \\
              "echo \$(base64 -w0 '${basePath}.sh') | base64 -d | bash" > '${basePath}.log' 2>&1 \\
              || echo "Command failed or timed out after ${timeoutSeconds} seconds" >> '${basePath}.log'
        """
    }

    String clusterSummaryScript() {
        return "NS='${currentConfig.namespace}'\nBLUEPRINT='${ecosystem_blueprint}'\n" + '''
echo "=== Blueprint conditions"
kubectl get blueprint "$BLUEPRINT" -n "$NS" -o jsonpath='{range .status.conditions[*]}{.type}={.status} {.reason}: {.message}{"\\n"}{end}'
echo "=== Dogus"
kubectl get dogus -n "$NS" -o wide
echo "=== Components"
kubectl get components -n "$NS" -o wide
echo "=== Pods"
kubectl get pods -n "$NS" -o wide
echo "=== Warning events (latest 50)"
kubectl get events -n "$NS" --field-selector type=Warning --sort-by=.lastTimestamp | tail -n 50
exit 0
'''
    }

    /** Describes and logs pods that are not ready or restarted, plus the logs of all operators. */
    String clusterDetailsScript() {
        return "NS='${currentConfig.namespace}'\n" + '''
echo "=== Nodes"
kubectl get nodes -o wide
echo "=== PVCs"
kubectl describe pvc -n "$NS"
echo "=== Dogu conditions"
kubectl get dogus -n "$NS" -o jsonpath='{range .items[*]}{.metadata.name}{"\\n"}{range .status.conditions[*]}  {.type}={.status} {.reason}: {.message}{"\\n"}{end}{end}'
echo "=== Component conditions"
kubectl get components -n "$NS" -o jsonpath='{range .items[*]}{.metadata.name}{"\\n"}{range .status.conditions[*]}  {.type}={.status} {.reason}: {.message}{"\\n"}{end}{end}'
echo "=== Events"
kubectl get events -n "$NS" --sort-by=.lastTimestamp

PODS=$(kubectl get pods -n "$NS" --no-headers)
UNHEALTHY=$(echo "$PODS" | awk '{split($2, r, "/")} NF && $3 != "Completed" && (r[1] != r[2] || $3 != "Running" || $4 > 0) {print $1}')
OPERATORS=$(echo "$PODS" | awk '$1 ~ /operator/ {print $1}')
for pod in $UNHEALTHY; do
  echo "=== Describe pod $pod"
  kubectl describe pod "$pod" -n "$NS"
  echo "=== Previous logs of pod $pod"
  kubectl logs "$pod" -n "$NS" --all-containers --prefix --previous --tail=200
done
for pod in $(printf '%s\\n' $UNHEALTHY $OPERATORS | sort -u); do
  echo "=== Logs of pod $pod"
  kubectl logs "$pod" -n "$NS" --all-containers --prefix --tail=500
done
exit 0
'''
    }

    /** Helm runs on the Jenkins agent and is only there after upgrade() installed it. */
    String helmStateCommand(String file) {
        String namespace = currentConfig.namespace
        return """
            set +x
            if command -v helm >/dev/null; then
              {
                timeout 30 helm list --all --namespace ${namespace}
                for release in ${COMPONENT_OPERATOR_CRD_RELEASE} ${BLUEPRINT_OPERATOR_CRD_RELEASE} ${ECOSYSTEM_CORE_RELEASE}; do
                  echo "=== History of \$release"
                  timeout 30 helm history "\$release" --namespace ${namespace} || true
                done
              } > '${file}' 2>&1 || true
            fi
        """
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
     *
     * If it fails, the logs are archived and the workspace is deleted, but only after all dogus are tested.
     */
    void runBlueprintIntegrationTests(config = [:]) {
        cleanupOnFailure("integration tests") {
            beginStep("run the integration tests of all dogus")
            testInstalledDogus(config)
            currentStep = ""
        }
    }

    /** Does the work of runBlueprintIntegrationTests(). */
    void testInstalledDogus(config) {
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

    /**
     * Upgrades the running ecosystem: first the operator CRDs, then ecosystem-core, then the blueprint, in that order,
     * each only if it is given. Waits until all components and the upgraded dogus are healthy and fails the build
     * otherwise. Needs a successful setup() before, since it uses its cluster connection and blueprint.
     *
     * Config (at least one of them):
     * - versionK8SComponentOperatorCrd, versionK8SBlueprintOperatorCrd: new versions of the CRD charts from "k8s"
     * - versionEcosystemCore: new version of the ITZ ecosystem-core chart from "k8s-itz"
     * - blueprintFile or blueprint: the new blueprint, see upgradeBlueprint()
     *
     * Optional config:
     * - upgradeTimeoutMinutes: how long to wait for each step, default 30
     *
     * The charts are upgraded with helm on the Jenkins agent, keeping the values the Coder template installed them
     * with (--reset-then-reuse-values: new chart defaults plus the previous values). The components setup() removed
     * stay disabled, see removeDisabledComponents().
     *
     * If it fails, the logs are archived and the workspace is deleted, see cleanupOnFailure().
     */
    void upgrade(config = [:]) {
        cleanupOnFailure("upgrade") {
            upgradeEcosystem(config)
        }
    }

    /** Does the work of upgrade(). */
    void upgradeEcosystem(config) {
        beginStep("validate the upgrade config")
        List<String> chartKeys = ["versionK8SComponentOperatorCrd", "versionK8SBlueprintOperatorCrd", "versionEcosystemCore"]
        boolean chartsChange = false
        for (int i = 0; i < chartKeys.size(); i++) {
            chartsChange = chartsChange || config[chartKeys[i]]
        }
        boolean blueprintChanges = config.blueprintFile || config.blueprint
        if (!chartsChange && !blueprintChanges) {
            script.error "MNBlueprintEcoSystem.upgrade() requires at least one of: ${chartKeys.join(', ')}, blueprintFile or blueprint"
        }
        if (blueprintChanges && !blueprintYaml) {
            script.error "MNBlueprintEcoSystem.upgrade() needs setup() first: the blueprint of the setup is missing"
        }
        int timeoutMinutes = (config.upgradeTimeoutMinutes ?: DEFAULT_UPGRADE_TIMEOUT_MINUTES) as int

        if (chartsChange) {
            beginStep("install helm on the Jenkins agent")
            installHelm()
            beginStep("log in to the helm registry")
            helmRegistryLogin()
            if (config.versionK8SComponentOperatorCrd) {
                helmUpgrade(COMPONENT_OPERATOR_CRD_RELEASE, K8S_CHART_NAMESPACE, COMPONENT_OPERATOR_CRD_RELEASE,
                        config.versionK8SComponentOperatorCrd as String, timeoutMinutes)
            }
            if (config.versionK8SBlueprintOperatorCrd) {
                helmUpgrade(BLUEPRINT_OPERATOR_CRD_RELEASE, K8S_CHART_NAMESPACE, BLUEPRINT_OPERATOR_CRD_RELEASE,
                        config.versionK8SBlueprintOperatorCrd as String, timeoutMinutes)
            }
            if (config.versionEcosystemCore) {
                // keep the components removed by setup() disabled, otherwise helm installs them again
                helmUpgrade(ECOSYSTEM_CORE_RELEASE, ITZ_ECOSYSTEM_CORE_CHART_NAMESPACE, "ecosystem-core",
                        config.versionEcosystemCore as String, timeoutMinutes, disabledComponentArgs(removedComponents))
            }
            // helm --wait does not cover the Component CRs: wait until the component operator upgraded all of them,
            // and before the blueprint, because the blueprint operator itself may have been upgraded
            beginStep("wait until all components are healthy after the chart upgrades")
            waitForComponentsHealthy(timeoutMinutes)
        }

        if (blueprintChanges) {
            beginStep("replace the blueprint")
            Map expectedDogus = upgradeBlueprint(readBlueprint(config))
            beginStep("blueprint verification after the upgrade (blueprint ready, dogus upgraded)")
            waitForBlueprintUpgraded(expectedDogus, timeoutMinutes)
            beginStep("wait until all components are healthy after the blueprint upgrade")
            waitForComponentsHealthy(timeoutMinutes)
        }
        currentStep = ""
        script.echo "Upgrade finished"
    }

    /**
     * Replaces the spec of the Blueprint CR the Coder template created with the new blueprint.
     *
     * The template does not apply the blueprint as passed: its ces-module merges its own dogus (cas, ldap, postfix),
     * dogu config (whole ldap and cas config) and global config (fqdn, domain, password policy, ...) into it. Those
     * parts are kept, see mergeUpgradeBlueprint(). Returns the expected version of every dogu that is not absent.
     */
    Map<String, String> upgradeBlueprint(String newYaml) {
        String namespace = currentConfig.namespace
        String currentJson = script.sh(returnStdout: true,
                script: "kubectl get blueprint ${ecosystem_blueprint} --namespace=${namespace} -o json")
        Map current = parseJson(currentJson)
        Map oldPassed = script.readYaml(text: blueprintYaml) as Map
        Map newPassed = script.readYaml(text: newYaml) as Map

        Map manifest = mergeUpgradeBlueprint(current, oldPassed, newPassed)
        String file = "${CONFIG_MAP_DIR}/blueprint-upgrade.yaml"
        script.writeYaml(file: file, data: manifest, overwrite: true)
        // replace, not apply: the whole spec is replaced, and the resourceVersion fails it if the CR changed meanwhile
        script.sh "kubectl replace --namespace=${namespace} -f ${file}"
        blueprintYaml = newYaml
        script.echo "Blueprint ${ecosystem_blueprint} upgraded"
        return expectedDoguVersions(manifest)
    }

    /**
     * Waits until the blueprint is healthy and completed, and every dogu of the blueprint that is installed runs the
     * expected version and is available. Dogus without a Dogu CR are not waited for, since they may be masked.
     */
    void waitForBlueprintUpgraded(Map<String, String> expectedDogus, int timeoutMinutes) {
        String namespace = currentConfig.namespace
        int attempts = Math.max(1, (int) (timeoutMinutes * 60 / COMPONENT_HEALTH_POLL_SECONDS))
        String waitingFor = ""
        for (int i = 0; i < attempts; i++) {
            String conditions = script.sh(returnStdout: true, script: "kubectl get blueprint ${ecosystem_blueprint} --namespace=${namespace} " +
                    "-o jsonpath='{.status.conditions[?(@.type==\"EcosystemHealthy\")].status} {.status.conditions[?(@.type==\"Completed\")].status}'").trim()
            String dogusJson = script.sh(returnStdout: true, script: "kubectl get dogus --namespace=${namespace} -o json")
            List<String> pending = pendingDogus(expectedDogus, parseDoguStates(dogusJson))
            if (conditions == "True True" && pending.isEmpty()) {
                script.echo "Blueprint upgraded, all dogus are at their expected version and available"
                return
            }
            waitingFor = "blueprint EcosystemHealthy/Completed: '${conditions}'" + (pending ? ", dogus: ${pending.join(', ')}" : "")
            script.echo "Blueprint upgrade not finished yet, waiting ${COMPONENT_HEALTH_POLL_SECONDS} seconds: ${waitingFor}"
            // Jenkins "sleep" step. The Map form is required: with a number, Groovy's built-in sleep(long ms) wins.
            //noinspection UnnecessaryQualifiedReference,GroovyAssignabilityCheck
            script.sleep(time: COMPONENT_HEALTH_POLL_SECONDS, unit: 'SECONDS')
        }
        script.error "Blueprint upgrade not finished after ${timeoutMinutes} minutes: ${waitingFor}"
    }

    /** Installs helm on the Jenkins agent from the official apt repository, unless it is already there. */
    void installHelm() {
        script.sh '''
            if ! command -v helm >/dev/null; then
              curl -fsSL https://packages.buildkite.com/helm-linux/helm-debian/gpgkey | gpg --dearmor | sudo tee /usr/share/keyrings/helm.gpg > /dev/null
              echo "deb [signed-by=/usr/share/keyrings/helm.gpg] https://packages.buildkite.com/helm-linux/helm-debian/any/ any main" | sudo tee /etc/apt/sources.list.d/helm-stable-debian.list
              sudo apt update
              sudo apt install -y helm
            fi
            helm version
        '''
    }

    void helmRegistryLogin() {
        script.withCredentials([[$class: 'UsernamePasswordMultiBinding', credentialsId: HELM_REGISTRY_CREDENTIALS,
                                 usernameVariable: 'HELM_REGISTRY_USER', passwordVariable: 'HELM_REGISTRY_PASSWORD']]) {
            // Single quotes: the shell resolves the variables, so the credentials never end up in the command text
            script.sh 'printf "%s" "$HELM_REGISTRY_PASSWORD" | helm registry login ' + HELM_REGISTRY +
                    ' --username "$HELM_REGISTRY_USER" --password-stdin'
        }
    }

    void helmUpgrade(String release, String chartNamespace, String chart, String version, int timeoutMinutes, String extraArgs = "") {
        beginStep("helm upgrade of ${release} to ${chartNamespace}/${chart}:${version}")
        script.sh "helm upgrade ${release} oci://${HELM_REGISTRY}/${chartNamespace}/${chart} --version ${version} " +
                "--namespace ${currentConfig.namespace} --reset-then-reuse-values --wait --wait-for-jobs --timeout ${timeoutMinutes}m" +
                extraArgs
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
     * Waits until every Component CR in the ecosystem namespace has health "available", except removedComponents.
     * Runs after the StorageClass and the ConfigMaps exist, since components waiting for them cannot become healthy
     * before. Fails the build with the unhealthy components after the timeout.
     */
    void waitForComponentsHealthy(int timeoutMinutes) {
        int attempts = Math.max(1, (int) (timeoutMinutes * 60 / COMPONENT_HEALTH_POLL_SECONDS))
        List<String> unhealthy = []
        for (int i = 0; i < attempts; i++) {
            List<Map> components = withoutComponents(getComponents(), removedComponents)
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
            components << [name            : item.metadata?.name as String,
                           health          : (item.status?.health ?: "") as String,
                           status          : (item.status?.status ?: "") as String,
                           version         : (item.spec?.version ?: "") as String,
                           installedVersion: (item.status?.installedVersion ?: "") as String]
        }
        return components.sort { it.name }
    }

    /**
     * Returns "name (health: x, status: y)" for every component whose health is not "available", and
     * "name (installed: x, expected: y)" for every component that does not run the version of its spec yet,
     * e.g. during an upgrade. Components without a version in their spec are only checked for their health.
     */
    @NonCPS
    static List<String> unhealthyComponents(List<Map> components) {
        List<String> result = []
        components.each {
            if (it.health != "available") {
                result << "${it.name} (health: ${it.health ?: 'pending'}, status: ${it.status ?: '-'})".toString()
            } else if (it.version && it.installedVersion && it.version != it.installedVersion) {
                result << "${it.name} (installed: ${it.installedVersion}, expected: ${it.version})".toString()
            }
        }
        return result
    }

    /** The components whose name is not in names. */
    @NonCPS
    static List<Map> withoutComponents(List<Map> components, List<String> names) {
        return components.findAll { !(names ?: []).contains(it.name) }
    }

    @NonCPS
    static Map parseJson(String json) {
        return new JsonSlurperClassic().parseText(json) as Map
    }

    /**
     * Reads full name, installed version and health of all Dogu CRs, by full name.
     */
    @NonCPS
    static Map<String, Map> parseDoguStates(String json) {
        def parsed = new JsonSlurperClassic().parseText(json)
        Map<String, Map> states = [:]
        parsed.items.each { item ->
            if (item.spec?.name) {
                states[item.spec.name as String] = [installedVersion: (item.status?.installedVersion ?: "") as String,
                                                    health          : (item.status?.health ?: "") as String]
            }
        }
        return states
    }

    /**
     * Returns "name (installed: x, expected: y, health: z)" for every expected dogu that is installed but not yet at
     * its expected version or not available. Dogus without a Dogu CR are skipped, since they may be masked.
     */
    @NonCPS
    static List<String> pendingDogus(Map<String, String> expected, Map<String, Map> states) {
        List<String> pending = []
        expected.each { String name, String version ->
            Map state = states[name]
            if (state != null && (state.installedVersion != version || state.health != "available")) {
                pending << "${name} (installed: ${state.installedVersion ?: '-'}, expected: ${version}, health: ${state.health ?: 'pending'})".toString()
            }
        }
        return pending
    }

    /**
     * Version of every dogu of the Blueprint manifest that is not absent, by full name. Dogus with version "latest"
     * or without a version are left out, since their exact version is unknown.
     */
    @NonCPS
    static Map<String, String> expectedDoguVersions(Map manifest) {
        Map<String, String> versions = [:]
        (manifest.spec?.blueprint?.dogus ?: []).each { dogu ->
            if (!dogu.absent && dogu.version && dogu.version != "latest") {
                versions[dogu.name as String] = dogu.version as String
            }
        }
        return versions
    }

    /**
     * Builds the Blueprint CR for an upgrade from the current CR, the blueprint passed to setup() and the new one.
     *
     * Everything the Coder template's ces-module added to or changed in the passed blueprint is kept: an entry of the
     * current CR (a dogu, the config of a dogu, a global config key) counts as set by the template when the blueprint
     * of the setup did not have it or had it different. All other entries come from the new blueprint, so entries
     * removed there are removed. The rest of the spec (displayName, blueprintMask, ...) comes from the new blueprint,
     * "stopped" from the current CR. Name, namespace, labels and resourceVersion are those of the current CR.
     */
    @NonCPS
    static Map mergeUpgradeBlueprint(Map current, Map oldPassed, Map newPassed) {
        Map currentBlueprint = (current.spec?.blueprint ?: [:]) as Map
        Map oldBlueprint = (oldPassed.spec?.blueprint ?: [:]) as Map
        Map newBlueprint = (newPassed.spec?.blueprint ?: [:]) as Map

        Map blueprint = new LinkedHashMap(newBlueprint)
        blueprint.dogus = mergeKeptEntries(currentBlueprint.dogus as List, oldBlueprint.dogus as List, newBlueprint.dogus as List, "name")
        blueprint.config = [
                dogus : mergeKeptMap(currentBlueprint.config?.dogus as Map, oldBlueprint.config?.dogus as Map, newBlueprint.config?.dogus as Map),
                global: mergeKeptEntries(currentBlueprint.config?.global as List, oldBlueprint.config?.global as List, newBlueprint.config?.global as List, "key"),
        ]
        if (currentBlueprint.containsKey("stopped")) {
            blueprint.stopped = currentBlueprint.stopped
        }

        Map spec = new LinkedHashMap((newPassed.spec ?: [:]) as Map)
        spec.blueprint = blueprint
        if (current.spec?.containsKey("stopped")) {
            spec.stopped = current.spec.stopped
        }

        Map metadata = [name           : current.metadata.name,
                        namespace      : current.metadata.namespace,
                        resourceVersion: current.metadata.resourceVersion]
        if (current.metadata.labels) {
            metadata.labels = current.metadata.labels
        }
        return [apiVersion: current.apiVersion, kind: current.kind, metadata: metadata, spec: spec]
    }

    /** mergeUpgradeBlueprint() for lists of maps identified by idKey, e.g. dogus by "name". Keeps the new order. */
    @NonCPS
    static List mergeKeptEntries(List current, List oldPassed, List newPassed, String idKey) {
        Map currentById = byId(current, idKey)
        Map oldById = byId(oldPassed, idKey)
        Map keptById = currentById.findAll { id, entry -> setByTemplate(entry, oldById[id]) }

        List result = []
        (newPassed ?: []).each { entry ->
            def id = entry[idKey]
            result << (keptById.containsKey(id) ? keptById.remove(id) : entry)
        }
        result.addAll(keptById.values())
        return result
    }

    /** mergeUpgradeBlueprint() for maps, e.g. dogu config by dogu name. */
    @NonCPS
    static Map mergeKeptMap(Map current, Map oldPassed, Map newPassed) {
        Map result = new LinkedHashMap(newPassed ?: [:])
        (current ?: [:]).each { key, value ->
            if (setByTemplate(value, (oldPassed ?: [:])[key])) {
                result[key] = value
            }
        }
        return result
    }

    @NonCPS
    private static Map byId(List entries, String idKey) {
        Map result = new LinkedHashMap()
        (entries ?: []).each { result[it[idKey]] = it }
        return result
    }

    /**
     * True if the current entry was not in the blueprint of the setup or differs from it. Values the API server or
     * the YAML round trip may add or drop (null, false, empty) are ignored when comparing.
     */
    @NonCPS
    private static boolean setByTemplate(Object currentEntry, Object oldEntry) {
        return oldEntry == null || normalized(currentEntry) != normalized(oldEntry)
    }

    @NonCPS
    private static Object normalized(Object value) {
        if (value instanceof Map) {
            Map result = new TreeMap()
            value.each { k, v ->
                Object n = normalized(v)
                if (n != null) {
                    result[k as String] = n
                }
            }
            return result.isEmpty() ? null : result
        }
        if (value instanceof List) {
            List result = value.collect { normalized(it) }
            return result.isEmpty() ? null : result
        }
        if (value == null || value == false || value == "") {
            return null
        }
        return value.toString()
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
