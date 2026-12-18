package com.cloudogu.ces.dogubuildlib

import groovy.json.JsonOutput
import org.junit.Test
import org.yaml.snakeyaml.Yaml

import static org.junit.Assert.*

class MNBlueprintEcoSystemTest {

    static final String BLUEPRINT = """apiVersion: k8s.cloudogu.com/v3
kind: Blueprint
metadata:
  name: my-blueprint
spec:
  blueprint:
    dogus:
      - name: official/redmine
        version: 5.1.3-4
"""

    static final Map VERSIONS = [
            versionEcosystemCore          : "2.1.0",
            versionK8SComponentOperatorCrd: "1.10.0",
            versionK8SBlueprintOperatorCrd: "3.3.0",
    ]

    /** Records cypress runs instead of starting docker; fails the run whose artifactPathPrefix is in failFor. */
    static class TestableEcoSystem extends MNBlueprintEcoSystem {
        List<Map> cypressRuns = []
        Map<String, Throwable> failFor = [:]

        TestableEcoSystem(Object script) {
            super(script, "gcloudCreds", "coderCreds")
            currentConfig = [namespace: "ecosystem"]
        }

        @Override
        void runCypressIntegrationTests(Object config) {
            cypressRuns.add(config as Map)
            Throwable error = failFor.get(config.artifactPathPrefix)
            if (error != null) {
                throw error
            }
        }
    }

    @Test
    void workspaceNameShouldUseBlueprintPrefix() {
        MNBlueprintEcoSystem eco = new MNBlueprintEcoSystem(new ScriptMock(), "gcloudCreds", "coderCreds", "redmine-")

        assertTrue(eco.coder_workspace.startsWith("test-bp-redmine-"))
        assertEquals(eco.MN_CODER_WORKSPACE, eco.coder_workspace)
        assertEquals(28, eco.coder_workspace.length())

        MNBlueprintEcoSystem longSuffix = new MNBlueprintEcoSystem(new ScriptMock(), "gcloudCreds", "coderCreds", "a-very-long-cluster-suffix-")
        assertEquals(32, longSuffix.coder_workspace.length())

        // MultiNodeEcoSystem keeps its own prefix
        assertTrue(new MultiNodeEcoSystem(new ScriptMock(), "gcloudCreds", "coderCreds").coder_workspace.startsWith("test-mn-"))
    }

    @Test
    void shouldUseBlueprintCoderTemplate() {
        assertEquals("k8s-ces-cluster-with-blueprint", new MNBlueprintEcoSystem(new ScriptMock(), "gcloudCreds", "coderCreds").MN_CODER_TEMPLATE)
        // MultiNodeEcoSystem keeps its own template
        assertEquals("k8s-ces-cluster", new MultiNodeEcoSystem(new ScriptMock(), "gcloudCreds", "coderCreds").MN_CODER_TEMPLATE)
    }

    @Test
    void setupShouldFailWhenBlueprintAndVersionsAreMissing() {
        MNBlueprintEcoSystem eco = new MNBlueprintEcoSystem(new ScriptMock(), "gcloudCreds", "coderCreds")

        RuntimeException ex = assertThrows(RuntimeException) {
            eco.setup([versionEcosystemCore: "2.1.0"])
        }

        assertTrue(ex.message.contains("blueprintFile or blueprint"))
        assertTrue(ex.message.contains("versionK8SComponentOperatorCrd"))
        assertTrue(ex.message.contains("versionK8SBlueprintOperatorCrd"))
        assertFalse(ex.message.contains("versionEcosystemCore"))
    }

    @Test
    void readBlueprintShouldReadFileFromWorkspace() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.files.put("blueprint.yaml", BLUEPRINT)
        MNBlueprintEcoSystem eco = new MNBlueprintEcoSystem(scriptMock, "gcloudCreds", "coderCreds")

        assertEquals(BLUEPRINT, eco.readBlueprint([blueprintFile: "blueprint.yaml"]))
    }

    @Test
    void readBlueprintShouldRejectYamlWithoutSpec() {
        MNBlueprintEcoSystem eco = new MNBlueprintEcoSystem(new ScriptMock(), "gcloudCreds", "coderCreds")

        RuntimeException ex = assertThrows(RuntimeException) {
            eco.readBlueprint([blueprint: "foo: bar"])
        }
        assertTrue(ex.message.contains("'spec' is missing"))
    }

    @Test
    void createMNParameterShouldSetBlueprintPinnedVersionsAndNoOtherDogus() {
        ScriptMock scriptMock = new ScriptMock()
        MNBlueprintEcoSystem eco = new MNBlueprintEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.coderRichParameters = [[name: "Disabled components", default_value: '["k8s/k8s-ces-control"]']]
        eco.blueprintYaml = BLUEPRINT

        eco.createMNParameter([machineType: "n2-standard-4", nodeCount: "1", namespace: "ecosystem",
                               additionalDogus: ["official/redmine"], additionalComponents: []] + VERSIONS)

        Map data = scriptMock.yamlFiles.get("integrationTests/mn_params_modified.yaml") as Map
        assertEquals(BLUEPRINT, data["Blueprint"])
        assertEquals([], data["Necessary dogus"])
        assertEquals([], data["Additional dogus"])
        assertEquals("2.1.0", data["Ecosystem Core Chart Version"])
        assertEquals("k8s-itz", data["Ecosystem-Core Chart Namespace"])
        assertEquals("k8s/k8s-component-operator-crd:1.10.0", data["Component-Operator-CRD"])
        assertEquals("k8s/k8s-blueprint-operator-crd:3.3.0", data["Blueprint-Operator-CRD"])
        // the template only creates the Velero secret if backup is enabled
        assertEquals(true, (scriptMock.yamlFiles.get(eco.MN_PARAMETER_FILE) as Map)['Enable Backup'])
    }

    @Test
    void ensureWorkspaceExistsShouldFailWhenWorkspaceIsMissing() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedDefaultShRetValue = "404"
        MNBlueprintEcoSystem eco = new MNBlueprintEcoSystem(scriptMock, "gcloudCreds", "coderCreds")

        RuntimeException ex = assertThrows(RuntimeException) {
            eco.ensureWorkspaceExists("my-ws")
        }

        assertTrue(ex.message.contains("'team-ces/my-ws' does not exist"))
        String curl = scriptMock.actualShMapArgs[0]
        assertTrue(curl.contains("https://coder.cloudogu.com/api/v2/users/team-ces/workspace/my-ws"))
        // the shell resolves the token, it must not be put into the command text
        assertTrue(curl.contains('Coder-Session-Token: $token'))
    }

    @Test
    void ensureWorkspaceExistsShouldPassWhenWorkspaceExists() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedDefaultShRetValue = "200"
        MNBlueprintEcoSystem eco = new MNBlueprintEcoSystem(scriptMock, "gcloudCreds", "coderCreds")

        eco.ensureWorkspaceExists("my-ws")
    }

    @Test
    void applyItzStorageClassShouldCreateLonghornSimpleOnGke() {
        ScriptMock scriptMock = new ScriptMock()
        MNBlueprintEcoSystem eco = new TestableEcoSystem(scriptMock)

        eco.applyItzStorageClass()

        Map manifest = scriptMock.yamlFiles.get(".mn-blueprint/storageclass-longhorn-simple.yaml") as Map
        assertEquals("StorageClass", manifest.kind)
        assertEquals([name: "longhorn-simple"], manifest.metadata)
        assertEquals("pd.csi.storage.gke.io", manifest.provisioner)
        assertEquals("WaitForFirstConsumer", manifest.volumeBindingMode)
        assertEquals(["kubectl apply -f .mn-blueprint/storageclass-longhorn-simple.yaml"], scriptMock.actualShStringArgs)
    }

    static final String GET_COMPONENTS = "kubectl get components --namespace=ecosystem -o json"

    /** Component list JSON; an empty health means the component is still installing. */
    static String componentsJson(Map<String, String> healthByName) {
        String items = healthByName.collect { String name, String health ->
            String status = health ? """{"health": "${health}", "status": "installed"}""" : '{"status": "installing"}'
            """{"metadata": {"name": "${name}"}, "status": ${status}}"""
        }.join(", ")
        return """{"items": [${items}]}"""
    }

    @Test
    void waitForComponentsHealthyShouldReturnOnceAllAreAvailable() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedShRetValueForScript.put(GET_COMPONENTS, [
                '{"items": []}',
                componentsJson(["k8s-loki": "", "k8s-dogu-operator": "available"]),
                componentsJson(["k8s-loki": "available", "k8s-dogu-operator": "available"]),
        ])
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)

        eco.waitForComponentsHealthy(15)

        assertEquals(20f, scriptMock.milliSecondsSleeped, 0f)
        assertTrue(scriptMock.actualEcho.any { it.contains("no components found yet") })
        assertTrue(scriptMock.actualEcho.any { it.contains("k8s-loki (health: pending, status: installing)") })
        assertEquals("All 2 components are healthy", scriptMock.actualEcho.last())
    }

    @Test
    void waitForComponentsHealthyShouldFailWithUnhealthyComponentsAfterTimeout() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedShRetValueForScript.put(GET_COMPONENTS,
                componentsJson(["k8s-prometheus": "unavailable", "k8s-dogu-operator": "available"]))
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)

        RuntimeException ex = assertThrows(RuntimeException) {
            eco.waitForComponentsHealthy(1)
        }

        assertEquals("Components not healthy after 1 minutes: k8s-prometheus (health: unavailable, status: installed)", ex.message)
        assertEquals(60f, scriptMock.milliSecondsSleeped, 0f)
    }

    @Test
    void unhealthyComponentsShouldReportComponentsNotAtTheirSpecVersion() {
        List<Map> components = [
                [name: "k8s-loki", health: "available", status: "installed", version: "3.5.0-2", installedVersion: "3.4.0-1"],
                [name: "k8s-dogu-operator", health: "available", status: "installed", version: "3.10.0", installedVersion: "3.10.0"],
                [name: "k8s-longhorn", health: "available", status: "installed", version: "", installedVersion: "1.8.0"],
        ]

        assertEquals(["k8s-loki (installed: 3.4.0-1, expected: 3.5.0-2)"], MNBlueprintEcoSystem.unhealthyComponents(components))
    }

    static final String GET_BLUEPRINT = "kubectl get blueprint blueprint-ces-module --namespace=ecosystem -o json"
    static final String GET_BLUEPRINT_CONDITIONS = "kubectl get blueprint blueprint-ces-module --namespace=ecosystem " +
            "-o jsonpath='{.status.conditions[?(@.type==\"EcosystemHealthy\")].status} {.status.conditions[?(@.type==\"Completed\")].status}'"
    static final String GET_DOGUS = "kubectl get dogus --namespace=ecosystem -o json"

    /** Blueprint passed to setup(). */
    static final String OLD_BLUEPRINT = """apiVersion: k8s.cloudogu.com/v3
kind: Blueprint
metadata:
  name: blueprint
spec:
  displayName: Blueprint SI 1
  blueprint:
    dogus:
      - name: official/redmine
        version: 5.1.3-4
    config:
      dogus:
        ldap:
          - key: password_change/mail_subject
            configRef: {name: blueprint-config, key: ldap.password_change-mail_subject}
        redmine:
          - key: logging/root
            value: ERROR
      global:
        - key: fqdn
          configRef: {name: blueprint-config, key: global.fqdn}
        - key: mail_address
          value: old@ces.invalid
"""

    /** Blueprint CR as the Coder template created it from OLD_BLUEPRINT, read back from the cluster. */
    static final Map CURRENT_CR = [
            apiVersion: "k8s.cloudogu.com/v3",
            kind      : "Blueprint",
            metadata  : [name: "blueprint-ces-module", namespace: "ecosystem", resourceVersion: "4711",
                         labels: [app: "ces"], uid: "abc", generation: 1],
            spec      : [
                    displayName: "Blueprint SI 1",
                    blueprint  : [
                            stopped: false,
                            dogus  : [
                                    // absent: false added by the API server, not a change by the template
                                    [name: "official/redmine", version: "5.1.3-4", absent: false],
                                    [name: "official/cas", version: "7.2.0-1"],
                                    [name: "official/ldap", version: "2.6.8-3"],
                                    [name: "official/postfix", version: "3.10.2-1"],
                            ],
                            config : [
                                    dogus : [
                                            ldap   : [[key: "admin_username", value: "team-ces"]],
                                            redmine: [[key: "logging/root", value: "ERROR"]],
                                    ],
                                    global: [
                                            [key: "fqdn", value: "34.1.2.3"],
                                            [key: "mail_address", value: "old@ces.invalid"],
                                            [key: "password-policy/min_length", value: "1"],
                                    ],
                            ],
                    ],
            ],
            status    : [conditions: []],
    ]

    static final String NEW_BLUEPRINT = """apiVersion: k8s.cloudogu.com/v3
kind: Blueprint
metadata:
  name: blueprint
spec:
  displayName: Blueprint SI 2
  blueprintMask:
    crRef: {name: blueprint-mask}
  blueprint:
    dogus:
      - name: official/redmine
        version: 5.1.4-1
      - name: official/scm
        version: 3.11.0-1
      - name: official/cas
        version: 7.3.0-1
    config:
      dogus:
        ldap:
          - key: password_change/mail_text
            configRef: {name: blueprint-config, key: ldap.password_change-mail_text}
        redmine:
          - key: logging/root
            value: WARN
      global:
        - key: fqdn
          configRef: {name: blueprint-config, key: global.fqdn}
        - key: mail_address
          value: new@ces.invalid
"""

    @Test
    void mergeUpgradeBlueprintShouldTakeNewBlueprintAndKeepWhatTheTemplateSet() {
        def yaml = new Yaml()
        Map merged = MNBlueprintEcoSystem.mergeUpgradeBlueprint(CURRENT_CR, yaml.load(OLD_BLUEPRINT) as Map, yaml.load(NEW_BLUEPRINT) as Map)

        assertEquals([name: "blueprint-ces-module", namespace: "ecosystem", resourceVersion: "4711", labels: [app: "ces"]], merged.metadata)
        assertEquals("Blueprint SI 2", merged.spec.displayName)
        assertEquals([crRef: [name: "blueprint-mask"]], merged.spec.blueprintMask)
        assertEquals(false, merged.spec.blueprint.stopped)
        assertFalse(merged.containsKey("status"))

        // new versions; cas, ldap, postfix keep the versions the template set
        assertEquals([
                [name: "official/redmine", version: "5.1.4-1"],
                [name: "official/scm", version: "3.11.0-1"],
                [name: "official/cas", version: "7.2.0-1"],
                [name: "official/ldap", version: "2.6.8-3"],
                [name: "official/postfix", version: "3.10.2-1"],
        ], merged.spec.blueprint.dogus)
        // the template replaced the whole ldap config
        assertEquals([
                ldap   : [[key: "admin_username", value: "team-ces"]],
                redmine: [[key: "logging/root", value: "WARN"]],
        ], merged.spec.blueprint.config.dogus)
        // fqdn and the password policy were set by the template, mail_address comes from the new blueprint
        assertEquals([
                [key: "fqdn", value: "34.1.2.3"],
                [key: "mail_address", value: "new@ces.invalid"],
                [key: "password-policy/min_length", value: "1"],
        ], merged.spec.blueprint.config.global)
    }

    @Test
    void expectedDoguVersionsShouldSkipAbsentAndLatestDogus() {
        Map manifest = [spec: [blueprint: [dogus: [
                [name: "official/redmine", version: "5.1.4-1"],
                [name: "official/scm", version: "3.11.0-1", absent: true],
                [name: "official/jenkins", version: "latest"],
        ]]]]

        assertEquals(["official/redmine": "5.1.4-1"], MNBlueprintEcoSystem.expectedDoguVersions(manifest))
    }

    @Test
    void upgradeShouldFailWithoutVersionsOrBlueprint() {
        RuntimeException ex = assertThrows(RuntimeException) {
            new TestableEcoSystem(new ScriptMock()).upgrade([:])
        }
        assertTrue(ex.message.contains("requires at least one of"))
    }

    @Test
    void upgradeShouldFailForBlueprintWithoutSetup() {
        RuntimeException ex = assertThrows(RuntimeException) {
            new TestableEcoSystem(new ScriptMock()).upgrade([blueprint: NEW_BLUEPRINT])
        }
        assertTrue(ex.message.contains("needs setup() first"))
    }

    @Test
    void upgradeShouldUpgradeCrdsBeforeEcosystemCoreAndWaitForComponents() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedShRetValueForScript.put(GET_COMPONENTS, componentsJson(["k8s-dogu-operator": "available"]))
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)

        eco.upgrade([versionEcosystemCore: "2.2.0", versionK8SComponentOperatorCrd: "1.11.0", versionK8SBlueprintOperatorCrd: "3.4.0",
                     upgradeTimeoutMinutes: 20])

        List<String> helm = scriptMock.actualShStringArgs.findAll { it.contains("helm ") && !it.contains("command -v helm") }
        assertEquals(4, helm.size())
        // the shell resolves the credentials, they must not be put into the command text
        assertEquals('printf "%s" "$HELM_REGISTRY_PASSWORD" | helm registry login registry.cloudogu.com --username "$HELM_REGISTRY_USER" --password-stdin', helm[0])
        String flags = "--namespace ecosystem --reset-then-reuse-values --wait --wait-for-jobs --timeout 20m"
        assertEquals("helm upgrade k8s-component-operator-crd oci://registry.cloudogu.com/k8s/k8s-component-operator-crd --version 1.11.0 ${flags}".toString(), helm[1])
        assertEquals("helm upgrade k8s-blueprint-operator-crd oci://registry.cloudogu.com/k8s/k8s-blueprint-operator-crd --version 3.4.0 ${flags}".toString(), helm[2])
        assertEquals("helm upgrade ecosystem-core oci://registry.cloudogu.com/k8s-itz/ecosystem-core --version 2.2.0 ${flags}".toString(), helm[3])
        assertTrue(scriptMock.actualShMapArgs.contains(GET_COMPONENTS))
        assertFalse(scriptMock.actualShMapArgs.contains(GET_BLUEPRINT))
    }

    /** Dogu list JSON with installed version and health per dogu. */
    static String dogusJson(Map<String, List<String>> versionAndHealthByName) {
        String items = versionAndHealthByName.collect { String name, List<String> vh ->
            """{"spec": {"name": "${name}", "version": "${vh[0]}"}, "status": {"installedVersion": "${vh[0]}", "health": "${vh[1]}"}}"""
        }.join(", ")
        return """{"items": [${items}]}"""
    }

    @Test
    void upgradeShouldReplaceBlueprintAndWaitUntilDogusAreUpgraded() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedShRetValueForScript.put(GET_BLUEPRINT, JsonOutput.toJson(CURRENT_CR))
        scriptMock.expectedShRetValueForScript.put(GET_BLUEPRINT_CONDITIONS, ["True True", "False False", "True True"])
        scriptMock.expectedShRetValueForScript.put(GET_DOGUS, [
                dogusJson(["official/redmine": ["5.1.3-4", "available"], "official/cas": ["7.2.0-1", "available"]]),
                dogusJson(["official/redmine": ["5.1.4-1", "unavailable"], "official/cas": ["7.2.0-1", "available"]]),
                dogusJson(["official/redmine": ["5.1.4-1", "available"], "official/cas": ["7.2.0-1", "available"]]),
        ])
        scriptMock.expectedShRetValueForScript.put(GET_COMPONENTS, componentsJson(["k8s-dogu-operator": "available"]))
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.blueprintYaml = OLD_BLUEPRINT

        eco.upgrade([blueprint: NEW_BLUEPRINT])

        Map manifest = scriptMock.yamlFiles.get(".mn-blueprint/blueprint-upgrade.yaml") as Map
        assertEquals("4711", manifest.metadata.resourceVersion)
        assertTrue(scriptMock.actualShStringArgs.contains("kubectl replace --namespace=ecosystem -f .mn-blueprint/blueprint-upgrade.yaml"))
        assertFalse(scriptMock.actualShStringArgs.any { it.contains("helm") })
        assertEquals(NEW_BLUEPRINT, eco.blueprintYaml)
        // waited while redmine was at the old version and then unavailable
        assertEquals(20f, scriptMock.milliSecondsSleeped, 0f)
        assertTrue(scriptMock.actualEcho.any { it.contains("official/redmine (installed: 5.1.3-4, expected: 5.1.4-1, health: available)") })
        assertTrue(scriptMock.actualEcho.any { it.contains("official/redmine (installed: 5.1.4-1, expected: 5.1.4-1, health: unavailable)") })
        assertEquals("Upgrade finished", scriptMock.actualEcho.last())
    }

    @Test
    void waitForBlueprintUpgradedShouldFailAfterTimeout() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedShRetValueForScript.put(GET_BLUEPRINT_CONDITIONS, "True True")
        scriptMock.expectedShRetValueForScript.put(GET_DOGUS, dogusJson(["official/redmine": ["5.1.3-4", "available"]]))
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)

        RuntimeException ex = assertThrows(RuntimeException) {
            eco.waitForBlueprintUpgraded(["official/redmine": "5.1.4-1"], 1)
        }

        assertTrue(ex.message.startsWith("Blueprint upgrade not finished after 1 minutes"))
        assertTrue(ex.message.contains("official/redmine (installed: 5.1.3-4, expected: 5.1.4-1"))
    }

    @Test
    void applyConfigMapsShouldApplyInlineAndFileConfigMaps() {
        ScriptMock scriptMock = new ScriptMock()
        MNBlueprintEcoSystem eco = new TestableEcoSystem(scriptMock)

        eco.applyConfigMaps([configMaps: ["my-config": [key: "value", port: 8080]], configMapFiles: ["k8s/extra.yaml"]])

        Map manifest = scriptMock.yamlFiles.get(".mn-blueprint/configmap-my-config.yaml") as Map
        assertEquals("ConfigMap", manifest.kind)
        assertEquals([name: "my-config", namespace: "ecosystem"], manifest.metadata)
        assertEquals([key: "value", port: "8080"], manifest.data)
        assertEquals([
                "kubectl apply --namespace=ecosystem -f .mn-blueprint/configmap-my-config.yaml",
                "kubectl apply --namespace=ecosystem -f k8s/extra.yaml",
        ], scriptMock.actualShStringArgs)
    }

    @Test
    void runBlueprintIntegrationTestsShouldTestAllDogusAndFailAtTheEnd() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedShRetValueForScript.put("kubectl get dogus --namespace=ecosystem -o json", '''{"items": [
            {"spec": {"name": "official/redmine", "version": "5.1.3-4"}},
            {"spec": {"name": "official/ldap", "version": "2.6.8-1"}},
            {"spec": {"name": "official/cas", "version": "7.1.0-1"}},
            {"spec": {"name": "official/scm", "version": "3.4.1-1"}},
            {"spec": {"name": "official/postfix", "version": "3.10.8-1"}},
            {"spec": {"name": "premium/foo", "version": "1.0.0-1"}}
        ]}''')
        scriptMock.existingFiles.addAll([
                "it-redmine/integrationTests", "it-redmine/integrationTests/cypress.config.ts", "it-redmine/integrationTests/package.json",
                "it-cas/integrationTests", "it-cas/integrationTests/cypress.json",
                "it-scm/integrationTests", "it-scm/integrationTests/cypress.config.js",
        ])
        scriptMock.files.put("it-redmine/integrationTests/package.json", '{"devDependencies": {"cypress": "^13.6.0"}}')
        scriptMock.checkoutUrlToThrow.put("https://github.com/cloudogu/postfix.git", new RuntimeException("tag not found"))

        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.failFor.put("scm", new RuntimeException("cypress failed"))

        RuntimeException ex = assertThrows(RuntimeException) {
            eco.runBlueprintIntegrationTests([excludeDogus: ["premium/foo"], cypressConfig: [timeoutInMinutes: 30]])
        }

        // build fails only after all dogus, listing every failed one
        assertEquals("Integration tests failed for: official/postfix:3.10.8-1, official/scm:3.4.1-1", ex.message)
        assertEquals(["it-cas", "it-ldap", "it-postfix", "it-redmine", "it-scm"], scriptMock.actualDirs)

        // only dogus with cypress.config.* are run, each with its own image and artifact prefix
        assertEquals(["redmine", "scm"], eco.cypressRuns.collect { it.artifactPathPrefix })
        assertEquals([timeoutInMinutes: 30, cypressImage: "cypress/included:13.6.0", artifactPathPrefix: "redmine"], eco.cypressRuns[0])
        assertEquals("cypress/included:7.1.0", eco.cypressRuns[1].cypressImage)

        Map redmineCheckout = scriptMock.actualCheckoutArgs.find { Map args ->
            List<Map> remotes = args.userRemoteConfigs as List<Map>
            (remotes[0].url as String).contains("redmine")
        }
        assertEquals([[name: "refs/tags/v5.1.3-4"]], redmineCheckout.branches)

        String summary = scriptMock.actualEcho.find { it.startsWith("Integration test summary") }
        assertTrue(summary.contains("passed  (1): official/redmine:5.1.3-4"))
        assertTrue(summary.contains("official/cas (cypress.json is not supported, only cypress.config.*)"))
        assertTrue(summary.contains("official/ldap (no integration tests)"))
        assertTrue(summary.contains("premium/foo (excluded)"))
        assertTrue(summary.contains("failed  (2)"))
        assertTrue(scriptMock.actualCatchErrorArgs.every { it.buildResult == "FAILURE" && it.catchInterruptions == false })
    }

    @Test
    void runBlueprintIntegrationTestsShouldUseRepoOverrides() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedShRetValueForScript.put("kubectl get dogus --namespace=ecosystem -o json",
                '{"items": [{"spec": {"name": "premium/foo", "version": "1.0.0-1"}}]}')
        scriptMock.existingFiles.addAll(["it-foo/integrationTests", "it-foo/integrationTests/cypress.config.js"])
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)

        eco.runBlueprintIntegrationTests([
                gitCredentialsId: "default-creds",
                doguRepos       : ["premium/foo": [repo: "https://example.invalid/foo.git", credentialsId: "foo-creds",
                                                   ref : "refs/heads/develop", cypressImage: "cypress/included:12.0.0"]]
        ])

        Map checkout = scriptMock.actualCheckoutArgs[0]
        assertEquals([[url: "https://example.invalid/foo.git", credentialsId: "foo-creds"]], checkout.userRemoteConfigs)
        assertEquals([[name: "refs/heads/develop"]], checkout.branches)
        assertEquals("cypress/included:12.0.0", eco.cypressRuns[0].cypressImage)
    }

    @Test
    void runBlueprintIntegrationTestsShouldRethrowBuildAbort() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedShRetValueForScript.put("kubectl get dogus --namespace=ecosystem -o json",
                '{"items": [{"spec": {"name": "official/scm", "version": "3.4.1-1"}}]}')
        scriptMock.existingFiles.addAll(["it-scm/integrationTests", "it-scm/integrationTests/cypress.config.js"])
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.failFor.put("scm", new InterruptedException("aborted"))

        assertThrows(InterruptedException) {
            eco.runBlueprintIntegrationTests()
        }
    }

    @Test
    void cypressVersionShouldReturnExactVersionOnly() {
        assertEquals("13.6.0", MNBlueprintEcoSystem.cypressVersion('{"devDependencies": {"cypress": "^13.6.0"}}'))
        assertEquals("12.1.0", MNBlueprintEcoSystem.cypressVersion('{"dependencies": {"cypress": "~12.1.0"}}'))
        assertNull(MNBlueprintEcoSystem.cypressVersion('{"devDependencies": {"cypress": ">=13 <14"}}'))
        assertNull(MNBlueprintEcoSystem.cypressVersion('{"devDependencies": {}}'))
    }

    /** Fails every sh command containing a key of failOn. */
    static class FailingScriptMock extends ScriptMock {
        Map<String, Throwable> failOn = [:]
        List<String> archived = []

        FailingScriptMock() {
            env.token = "secret"
            expectedDefaultShRetValue = "True True"
        }

        @Override
        String sh(String args) {
            String result = super.sh(args)
            failIfExpected(args)
            return result
        }

        @Override
        String sh(Map<String, Object> args) {
            String result = super.sh(args)
            failIfExpected(args.script.toString())
            return result
        }

        void failIfExpected(String command) {
            Throwable error = failOn.find { command.contains(it.key) }?.value
            if (error != null) {
                throw error
            }
        }

        @Override
        def archiveArtifacts(Map<String, Object> args) {
            archived.add(args.artifacts.toString())
        }

        int count(String part) {
            return allActualArgs.count { it.contains(part) } as int
        }
    }

    /** Runs the real setup() without asking Coder for the template parameters. */
    static class OfflineEcoSystem extends MNBlueprintEcoSystem {
        OfflineEcoSystem(Object script) {
            super(script, "gcloudCreds", "coderCreds")
        }

        @Override
        def getRichParameters(String baseUrl, String orgId, String templateName) {
            return [[name: "Disabled components", default_value: '[]']]
        }
    }

    static final String DELETE = "coder delete --yes"
    static final Map SETUP = [blueprint: BLUEPRINT] + VERSIONS

    static String workspaceRequest(MNBlueprintEcoSystem eco) {
        return 'curl -s -w "\\n%{http_code}" -H "Coder-Session-Token: $token" ' +
                "'https://coder.cloudogu.com/api/v2/users/team-ces/workspace/${eco.coder_workspace}'"
    }

    static String workspaceResponse(String jobStatus) {
        return """{"latest_build": {"job": {"status": "${jobStatus}"}}}\n200"""
    }

    @Test
    void failedCreateShouldCollectLogsDeleteWorkspaceOnceAndRethrow() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        RuntimeException error = new RuntimeException("create failed")
        scriptMock.failOn.put("coder create", error)
        MNBlueprintEcoSystem eco = new OfflineEcoSystem(scriptMock)
        // an active build has to finish before the workspace can be deleted
        scriptMock.expectedShRetValueForScript.put(workspaceRequest(eco), [workspaceResponse("running"), workspaceResponse("failed")])

        Throwable thrown = assertThrows(RuntimeException) {
            eco.cleanupOnFailure { eco.setup(SETUP) }
        }
        eco.destroy()

        assertSame(error, thrown)
        assertEquals(1, scriptMock.count(DELETE))
        assertEquals(["mn-failure-logs/${eco.coder_workspace}/*.log".toString()], scriptMock.archived)
        assertEquals(10f, scriptMock.milliSecondsSleeped, 0f)
        assertTrue(scriptMock.allActualArgs.findIndexOf { it.contains("base64 -d | bash") } <
                scriptMock.allActualArgs.findIndexOf { it.contains(DELETE) })
    }

    @Test
    void failedCreateShouldNotDeleteWorkspaceThatDoesNotExist() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        scriptMock.failOn.put("coder create", new RuntimeException("create failed"))
        MNBlueprintEcoSystem eco = new OfflineEcoSystem(scriptMock)
        scriptMock.expectedShRetValueForScript.put(workspaceRequest(eco), '{"message": "not found"}\n404')

        assertThrows(RuntimeException) { eco.setup(SETUP) }
        eco.destroy()

        assertEquals(0, scriptMock.count(DELETE))
    }

    @Test
    void setupFailingBeforeCreationShouldNotCleanUp() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        scriptMock.failOn.put("make install-yq", new RuntimeException("no yq"))

        assertThrows(RuntimeException) { new OfflineEcoSystem(scriptMock).setup(SETUP) }

        assertEquals(0, scriptMock.count(DELETE))
        assertTrue(scriptMock.archived.isEmpty())
    }

    @Test
    void abortWhileWaitingForBlueprintShouldStopAndCleanUp() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        scriptMock.failOn.put("kubectl get blueprint", new InterruptedException("aborted"))

        assertThrows(InterruptedException) { new OfflineEcoSystem(scriptMock).setup(SETUP) }

        assertEquals(0f, scriptMock.milliSecondsSleeped, 0f)
        assertEquals(1, scriptMock.count(DELETE))
    }

    @Test
    void reusedWorkspaceShouldOnlyGetItsLogsCollected() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        scriptMock.failOn.put("docker login", new RuntimeException("login failed"))
        MNBlueprintEcoSystem eco = new OfflineEcoSystem(scriptMock) {
            @Override
            void ensureWorkspaceExists(String workspace) {}
        }

        assertThrows(RuntimeException) { eco.setup(SETUP + [clustername: "my-ws"]) }
        eco.destroy()

        assertEquals(["mn-failure-logs/my-ws/*.log"], scriptMock.archived)
        assertEquals(0, scriptMock.count(DELETE))
    }

    @Test
    void keepWorkspaceOnFailureShouldAlsoPreventDestroy() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        scriptMock.failOn.put("coder create", new RuntimeException("create failed"))
        MNBlueprintEcoSystem eco = new OfflineEcoSystem(scriptMock)

        assertThrows(RuntimeException) { eco.setup(SETUP + [keepWorkspaceOnFailure: true]) }
        eco.destroy()

        assertEquals(1, scriptMock.archived.size())
        assertEquals(0, scriptMock.count(DELETE))
    }

    @Test
    void failedUpgradeShouldCleanUpEvenIfLogsAndStatusCannotBeRead() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        RuntimeException error = new RuntimeException("upgrade failed")
        scriptMock.failOn.put("helm upgrade", error)
        scriptMock.failOn.put("base64 -d", new RuntimeException("no logs"))
        scriptMock.failOn.put("/api/v2/users/", new RuntimeException("no status"))
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.setMnWorkspaceCreated(true)

        Throwable thrown = assertThrows(RuntimeException) { eco.upgrade([versionEcosystemCore: "2.2.0"]) }

        assertSame(error, thrown)
        assertEquals(1, scriptMock.archived.size())
        assertEquals(1, scriptMock.count(DELETE))
    }

    @Test
    void failedDeletionShouldKeepOriginalErrorAndLetDestroyRetry() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        scriptMock.failOn.put(DELETE, new RuntimeException("delete failed"))
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.setMnWorkspaceCreated(true)

        RuntimeException ex = assertThrows(RuntimeException) {
            eco.cleanupOnFailure { throw new RuntimeException("own step failed") }
        }
        assertEquals("own step failed", ex.message)
        assertTrue(scriptMock.actualEcho.any { it.contains("delete it manually") })

        scriptMock.failOn.clear()
        eco.destroy()
        assertEquals(2, scriptMock.count(DELETE))
    }

    @Test
    void destroyShouldWaitForActiveCoderBuild() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.setMnWorkspaceCreated(true)
        scriptMock.expectedShRetValueForScript.put(workspaceRequest(eco),
                [workspaceResponse("running"), workspaceResponse("running"), workspaceResponse("succeeded")])

        eco.destroy()

        assertEquals(20f, scriptMock.milliSecondsSleeped, 0f)
        assertEquals(1, scriptMock.count(DELETE))
    }

    @Test
    void destroyShouldTryToDeleteIfCoderBuildNeverFinishes() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.setMnWorkspaceCreated(true)
        scriptMock.expectedShRetValueForScript.put(workspaceRequest(eco), workspaceResponse("running"))

        eco.destroy()

        assertEquals(1800f, scriptMock.milliSecondsSleeped, 0f)
        assertEquals(1, scriptMock.count(DELETE))
    }

    @Test
    void cleanupOnFailureShouldNotDeleteWorkspaceOnSuccess() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.setMnWorkspaceCreated(true)

        eco.cleanupOnFailure { scriptMock.sh("true") }

        assertEquals(["true"], scriptMock.allActualArgs)
        eco.destroy()
        assertEquals(1, scriptMock.count(DELETE))
    }

    @Test
    void logScriptsShouldBeValidShell() {
        TestableEcoSystem eco = new TestableEcoSystem(new ScriptMock())

        [eco.clusterSummaryScript(), eco.clusterDetailsScript(), eco.helmStateCommand("helm.log")].each { String content ->
            Process process = ["bash", "-n", "-c", content].execute()
            String errors = process.err.text
            assertEquals(errors, 0, process.waitFor())
        }
        assertFalse((eco.clusterSummaryScript() + eco.clusterDetailsScript()).contains("secret"))
    }

    static final String NS = "ecosystem"

    @Test
    void diagnoseWorkspaceStateShouldNameTheFirstPartOfCoderCreateThatIsNotDone() {
        assertTrue(MNBlueprintEcoSystem.diagnoseWorkspaceState("Command failed or timed out after 120 seconds", NS)
                .startsWith("GKE cluster or Coder workspace creation failed"))
        assertEquals("GKE cluster creation failed: the cluster or its namespace 'ecosystem' cannot be reached",
                MNBlueprintEcoSystem.diagnoseWorkspaceState("cluster=unreachable", NS))
        assertEquals("ecosystem-core installation failed: the helm release 'ecosystem-core' does not exist",
                MNBlueprintEcoSystem.diagnoseWorkspaceState("cluster=reachable\necosystemCore=\nblueprint=missing", NS))
        assertEquals("ecosystem-core installation failed: the helm release 'ecosystem-core' is 'failed'",
                MNBlueprintEcoSystem.diagnoseWorkspaceState("cluster=reachable\necosystemCore=failed\nblueprint=missing", NS))
        assertEquals("blueprint verification failed: ecosystem-core is installed, but the blueprint was not created",
                MNBlueprintEcoSystem.diagnoseWorkspaceState("cluster=reachable\necosystemCore=deployed\nblueprint=missing", NS))
        assertEquals("blueprint verification failed: ecosystem-core is installed, but the blueprint is not ready " +
                "(EcosystemHealthy=False, Completed=False): EcosystemHealthy: dogu redmine is not available;",
                MNBlueprintEcoSystem.diagnoseWorkspaceState("cluster=reachable\necosystemCore=deployed\nblueprint=False False\n" +
                        "blueprintMessage=EcosystemHealthy: dogu redmine is not available;", NS))
        assertEquals("blueprint verification failed: ecosystem-core is installed, but the blueprint is not ready " +
                "(EcosystemHealthy=unknown, Completed=unknown)",
                MNBlueprintEcoSystem.diagnoseWorkspaceState("cluster=reachable\necosystemCore=deployed\nblueprint=\nblueprintMessage=", NS))
        assertTrue(MNBlueprintEcoSystem.diagnoseWorkspaceState("cluster=reachable\necosystemCore=deployed\nblueprint=True True", NS)
                .contains("after the blueprint verification"))
    }

    @Test
    void diagnoseWorkspaceStateShouldShortenLongBlueprintMessages() {
        String diagnosis = MNBlueprintEcoSystem.diagnoseWorkspaceState(
                "cluster=reachable\necosystemCore=deployed\nblueprint=False False\nblueprintMessage=" + ("x" * 2000), NS)

        assertTrue(diagnosis.endsWith("x" * MNBlueprintEcoSystem.MAX_DIAGNOSIS_MESSAGE_LENGTH + "..."))
    }

    @Test
    void failedCreateShouldReportWhichPartOfCoderCreateFailed() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        scriptMock.failOn.put("coder create", new RuntimeException("script returned exit code 1"))
        scriptMock.files.put(".mn-blueprint/diagnosis.log", "cluster=reachable\necosystemCore=deployed\nblueprint=False False\nblueprintMessage=")
        MNBlueprintEcoSystem eco = new OfflineEcoSystem(scriptMock)
        scriptMock.expectedShRetValueForScript.put(workspaceRequest(eco), workspaceResponse("failed"))

        assertThrows(RuntimeException) { eco.setup(SETUP) }

        assertEquals(("'setup' failed in step '${MNBlueprintEcoSystem.STEP_CREATE_WORKSPACE}': blueprint verification failed: " +
                "ecosystem-core is installed, but the blueprint is not ready (EcosystemHealthy=False, Completed=False). " +
                "Error: script returned exit code 1").toString(), eco.failureReason)
        assertTrue(scriptMock.actualEcho.contains("========== FAILURE: ${eco.failureReason}".toString()))
        // diagnosed while the workspace still exists
        assertTrue(scriptMock.allActualArgs.findIndexOf { it.contains("diagnosis.sh") } <
                scriptMock.allActualArgs.findIndexOf { it.contains(DELETE) })
    }

    @Test
    void failedStepAfterCreateShouldBeReportedWithoutDiagnosis() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        scriptMock.failOn.put("storageclass-longhorn-simple", new RuntimeException("apply failed"))
        scriptMock.env.TOKEN_ID = "id"
        scriptMock.env.TOKEN_SECRET = "secret"
        MNBlueprintEcoSystem eco = new OfflineEcoSystem(scriptMock)
        scriptMock.expectedShRetValueForScript.put(workspaceRequest(eco), workspaceResponse("succeeded"))

        assertThrows(RuntimeException) { eco.setup(SETUP) }

        assertEquals("'setup' failed in step 'create the StorageClass longhorn-simple'. Error: apply failed", eco.failureReason)
        assertEquals(0, scriptMock.count("diagnosis.sh"))
    }

    @Test
    void failedUpgradeShouldReportTheHelmUpgradeOfEcosystemCore() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        scriptMock.failOn.put("helm upgrade ecosystem-core", new RuntimeException("helm failed"))
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)

        assertThrows(RuntimeException) { eco.upgrade([versionEcosystemCore: "2.1.0"]) }

        assertEquals("'upgrade' failed in step 'helm upgrade of ecosystem-core to k8s-itz/ecosystem-core:2.1.0'. Error: helm failed",
                eco.failureReason)
    }

    @Test
    void successfulCallShouldResetTheFailureReason() {
        FailingScriptMock scriptMock = new FailingScriptMock()
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.failureReason = "old failure"

        eco.cleanupOnFailure { scriptMock.sh("true") }

        assertEquals("", eco.failureReason)
    }

    @Test
    void describeFailureShouldNameAbortsInsteadOfTheirMessage() {
        assertEquals("'upgrade' failed in step 'replace the blueprint'. Error: aborted or timed out",
                MNBlueprintEcoSystem.describeFailure("upgrade", "replace the blueprint", "", new InterruptedException("x")))
        assertEquals("'pipeline' failed. Error: boom",
                MNBlueprintEcoSystem.describeFailure("pipeline", "", "", new RuntimeException("boom")))
    }

    @Test
    void diagnosisScriptShouldBeValidShellAndReadNoSecretData() {
        String content = new TestableEcoSystem(new ScriptMock()).workspaceDiagnosisScript()

        Process process = ["bash", "-n", "-c", content].execute()
        String errors = process.err.text
        assertEquals(errors, 0, process.waitFor())
        assertFalse(content.contains(".data"))
    }

    @Test
    void disabledComponentsShouldAddToTheTemplateDefaultsWithoutDuplicates() {
        assertEquals(["k8s/k8s-ces-control", "k8s/k8s-jenkins-agent-integration"],
                MNBlueprintEcoSystem.disabledComponents(["k8s/k8s-ces-control"],
                        ["k8s/k8s-jenkins-agent-integration", "k8s/k8s-ces-control"]))
        assertEquals(["k8s/k8s-ces-control"], MNBlueprintEcoSystem.disabledComponents(["k8s/k8s-ces-control"], null))
        assertEquals([], MNBlueprintEcoSystem.disabledComponents(null, null))
    }

    @Test
    void createMNParameterShouldPassDisabledComponentsToTheTemplate() {
        ScriptMock scriptMock = new ScriptMock()
        MNBlueprintEcoSystem eco = new MNBlueprintEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.coderRichParameters = [[name: "Disabled components", default_value: '["k8s/k8s-ces-control"]']]
        eco.blueprintYaml = BLUEPRINT

        eco.createMNParameter([machineType: "n2-standard-4", nodeCount: "1", namespace: "ecosystem", additionalDogus: [],
                               additionalComponents: [], disabledComponents: ["k8s/k8s-jenkins-agent-integration"]] + VERSIONS)

        Map data = scriptMock.yamlFiles.get("integrationTests/mn_params_modified.yaml") as Map
        assertEquals(["k8s/k8s-ces-control", "k8s/k8s-jenkins-agent-integration"], data["Disabled components"])
    }

    @Test
    void componentNamesShouldDropTheHelmNamespaceAndDuplicates() {
        assertEquals(["k8s-jenkins-agent-integration", "k8s-loki"],
                MNBlueprintEcoSystem.componentNames(["k8s/k8s-jenkins-agent-integration", "k8s-loki", "other/k8s-loki"]))
        assertEquals([], MNBlueprintEcoSystem.componentNames(null))
    }

    @Test
    void componentNamesShouldRejectNamesThatAreNoKubernetesNames() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException) {
            MNBlueprintEcoSystem.componentNames(["k8s/foo; rm -rf /"])
        }
        assertTrue(ex.message.contains("foo; rm -rf /"))
    }

    @Test
    void removeDisabledComponentsShouldDeleteTheirComponentCrsWithoutWaiting() {
        ScriptMock scriptMock = new ScriptMock()
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.removedComponents = ["k8s-jenkins-agent-integration", "k8s-ces-control"]

        eco.removeDisabledComponents()

        assertEquals(["kubectl delete component k8s-jenkins-agent-integration --namespace=ecosystem --ignore-not-found --wait=false",
                      "kubectl delete component k8s-ces-control --namespace=ecosystem --ignore-not-found --wait=false"],
                scriptMock.actualShStringArgs.findAll { it.startsWith("kubectl delete component") })
    }

    @Test
    void waitForComponentsHealthyShouldIgnoreRemovedComponents() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedShRetValueForScript.put(GET_COMPONENTS,
                componentsJson(["k8s-jenkins-agent-integration": "unavailable", "k8s-dogu-operator": "available"]))
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.removedComponents = ["k8s-jenkins-agent-integration"]

        eco.waitForComponentsHealthy(1)

        assertEquals("All 1 components are healthy", scriptMock.actualEcho.last())
        assertEquals(0f, scriptMock.milliSecondsSleeped, 0f)
    }

    @Test
    void upgradeShouldKeepRemovedComponentsDisabledInEcosystemCore() {
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.expectedShRetValueForScript.put(GET_COMPONENTS, componentsJson(["k8s-dogu-operator": "available"]))
        TestableEcoSystem eco = new TestableEcoSystem(scriptMock)
        eco.removedComponents = ["k8s-jenkins-agent-integration"]

        eco.upgrade([versionEcosystemCore: "2.2.0", versionK8SComponentOperatorCrd: "1.11.0", upgradeTimeoutMinutes: 20])

        List<String> helm = scriptMock.actualShStringArgs.findAll { it.startsWith("helm upgrade") }
        assertFalse(helm[0].contains("--set"))
        assertEquals("helm upgrade ecosystem-core oci://registry.cloudogu.com/k8s-itz/ecosystem-core --version 2.2.0 " +
                "--namespace ecosystem --reset-then-reuse-values --wait --wait-for-jobs --timeout 20m" +
                " --set ecosystem-core.components.k8s-jenkins-agent-integration.disabled=true", helm[1])
    }
}
