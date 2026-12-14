package com.cloudogu.ces.dogubuildlib

import org.junit.Test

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
}
