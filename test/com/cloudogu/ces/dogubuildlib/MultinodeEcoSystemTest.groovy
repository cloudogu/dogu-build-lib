package com.cloudogu.ces.dogubuildlib

import groovy.json.JsonSlurper
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito
import org.mockito.junit.MockitoJUnitRunner
import org.yaml.snakeyaml.Yaml

import static org.junit.Assert.*
import static org.mockito.ArgumentMatchers.anyMap
import static org.mockito.ArgumentMatchers.anyString
import static org.mockito.Mockito.doAnswer
import static org.mockito.Mockito.verify

@RunWith(MockitoJUnitRunner)
class MultiNodeEcoSystemTest {

    interface ScriptStub {
        Object readYaml(Map args);
        void writeYaml(Map args);
        void sh(String cmd);
        void echo(String msg);
        void error(String msg);
    }

    interface CredentialsScriptStub extends ScriptStub {
        Object string(Map args);
        void withCredentials(List credentials, Closure body);
        void withEnv(List env, Closure body);
        String libraryResource(String path);
        void writeFile(Map args);
    }

    private static CredentialsScriptStub credentialsScript() {
        CredentialsScriptStub script = Mockito.mock(CredentialsScriptStub)
        doAnswer({ invocation -> invocation.getArgument(1).call() })
                .when(script).withCredentials(Mockito.anyList(), Mockito.any(Closure))
        doAnswer({ invocation -> invocation.getArgument(1).call() })
                .when(script).withEnv(Mockito.anyList(), Mockito.any(Closure))
        Mockito.when(script.libraryResource(anyString())).thenReturn("script content")
        return script
    }

    @Test
    void destroyShouldNotDeleteWithoutCreatedWorkspace() {
        CredentialsScriptStub script = credentialsScript()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(script, "gcloudCreds", "coderCreds")
        Mockito.clearInvocations(script)

        eco.destroy()

        verify(script, Mockito.never()).sh(anyString())
    }

    @Test
    void destroyShouldRunTheDeleteScriptForTheWorkspace() {
        CredentialsScriptStub script = credentialsScript()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(script, "gcloudCreds", "coderCreds")
        eco.mnWorkspaceCreated = true
        Mockito.clearInvocations(script)

        eco.destroy()

        verify(script).libraryResource("com/cloudogu/ces/dogubuildlib/coder-delete-workspace.sh")
        verify(script).writeFile([file: "coder-delete-workspace.sh", text: "script content"])
        ArgumentCaptor<List> env = ArgumentCaptor.forClass(List)
        verify(script).withEnv(env.capture(), Mockito.any(Closure))
        assertEquals(["CODER_WS=${eco.coder_workspace}".toString()], env.getValue()*.toString())
        verify(script).sh("sh coder-delete-workspace.sh")
    }

    @Test
    void provisionShouldThrowErrorAndMentionSetup() {
        // Arrange
        ScriptStub script = Mockito.mock(ScriptStub.class)

        doAnswer({ invocation ->
            String msg = invocation.getArgument(0)
            throw new RuntimeException(msg)
        }).when(script).error(anyString())

        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(script, "gcloudCreds", "coderCreds")

        // Act
        RuntimeException ex = assertThrows(RuntimeException) {
            eco.provision("/mnt")
        }

        // Assert
        assertTrue(ex.message.contains("provisioning is not supported in Multinode-Ecosystem"))
        assertTrue(ex.message.contains("setup(config = [:])"))
    }

    @Test
    void provisionWithAllParametersShouldThrowError() {
        ScriptStub script = Mockito.mock(ScriptStub.class)
        doAnswer({ invocation -> throw new RuntimeException(invocation.getArgument(0) as String) }).when(script).error(anyString())
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(script, "gcloudCreds", "coderCreds")

        // Without an override for every signature, this call would provision a classic VM.
        RuntimeException ex = assertThrows(RuntimeException) {
            eco.provision("/mnt", "n2-highmem-4", 30, false)
        }

        assertTrue(ex.message.contains("provisioning is not supported in Multinode-Ecosystem"))
    }

    @Test
    void escapeTokenShouldEscapeDollarSigns() {
        assertEquals("abc\\\$def", MultiNodeEcoSystem.escapeToken("abc\$def"))
        assertEquals("\\\$TOKEN", MultiNodeEcoSystem.escapeToken("\$TOKEN"))
        assertEquals("noDollar", MultiNodeEcoSystem.escapeToken("noDollar"))
    }

    @Test
    void getDefaultValueByNameShouldReturnMatchingDefault() {
        // Arrange
        ScriptStub script = Mockito.mock(ScriptStub)
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(script, "gcloudCreds", "coderCreds")

        eco.coderRichParameters = [
                [name: "Ecosystem Core Chart Version", default_value: "1.2.3"],
                [name: "Foo", default_value: "bar"]
        ]

        // Act + Assert
        assertEquals("1.2.3", eco.getDefaultValueByName("Ecosystem Core Chart Version"))
        assertEquals("bar", eco.getDefaultValueByName("Foo"))
        assertNull(eco.getDefaultValueByName("Unknown"))
    }

    @Test
    void getDefaultValueByNameAsListShouldReturnIndentedDashList() {
        // Arrange
        ScriptStub script = Mockito.mock(ScriptStub)
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(script, "gcloudCreds", "coderCreds")

        eco.coderRichParameters = [
                [name: "Disabled components", default_value: '["comp1","comp2"]']
        ]

        // Act
        String result = eco.getDefaultValueByNameAsList("Disabled components")

        // Assert
        assertEquals("""  - comp1
  - comp2""", result)
    }

    @Test
    void createMNParameterShouldMergeAdditionalDogusAndComponentsIntoYaml() {
        // Arrange
        ScriptStub script = Mockito.mock(ScriptStub)
        Yaml yaml = new Yaml()

        // readYaml(text: ...) -> parse text of createMnParameter
        doAnswer({ invocation ->
            Map args = invocation.getArgument(0)
            String text = args.text as String
            return yaml.load(text)
        }).when(script).readYaml(anyMap())

        // writeYaml(file: ..., data: ...) -> get yaml
        ArgumentCaptor<Map> writeYamlCaptor = ArgumentCaptor.forClass(Map)
        doAnswer({ invocation -> null }).when(script).writeYaml(anyMap())

        // sh("rm -f ...") fallthrough
        doAnswer({ invocation -> null }).when(script).sh(anyString())
        doAnswer({ invocation -> null }).when(script).echo(anyString())

        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(script, "gcloudCreds", "coderCreds")

        // Predefine defaults
        eco.coderRichParameters = [
                [name: "Ecosystem Core Chart Version",   default_value: "1.2.3"],
                [name: "Component-Operator-CRD",        default_value: "k8s/k8s-component-operator-crd:1.0.0"],
                [name: "Blueprint-Operator-CRD",        default_value: "k8s/k8s-blueprint-operator-crd:1.0.0"],
                [name: "Disabled components",           default_value: '["compX","compY"]']
        ]

        Map config = [
                additionalDogus     : ["official/mydogu"],
                additionalComponents: ["k8s/my-component"]
        ]

        // Act
        eco.createMNParameter(config)

        // Assert – writeYaml called once
        verify(script).writeYaml(writeYamlCaptor.capture())
        Map args = writeYamlCaptor.value
        assertEquals("integrationTests/mn_params_modified.yaml", args.file)

        Map data = args.data as Map
        assertNotNull(data)

        // 1) Necessary dogus + mydogu
        List necessaryDogus = data["Necessary dogus"] as List
        assertTrue(necessaryDogus.contains("official/postfix"))
        assertTrue(necessaryDogus.contains("official/ldap"))
        assertTrue(necessaryDogus.contains("official/cas"))
        assertTrue(necessaryDogus.contains("official/mydogu"))

        // 2) Additional dogus is empty
        List additionalDogus = data["Additional dogus"] as List
        assertNotNull(additionalDogus)
        assertTrue(additionalDogus.isEmpty())

        // 3) Base components contains only the additionally passed components
        List baseComponents = data["Base components"] as List
        assertEquals(["k8s/my-component"], baseComponents)

        // 4) Disabled components contains passed values
        List disabledComponents = data["Disabled components"] as List
        assertEquals(["compX", "compY"], disabledComponents)

        // 5) Ecosystem Core Chart Version from default
        assertEquals("1.2.3", data["Ecosystem Core Chart Version"])

        // Optional: check for deleting file
        verify(script).sh("rm -f integrationTests/mn_params_modified.yaml")
    }

    @Test
    void installDoguWithExplicitVersionShouldApplyDoguCR() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]

        // Act
        eco.installDogu("official/cockpit", "2.5.0-1")

        // Assert
        assertEquals(1, scriptMock.actualShStringArgs.size())
        String applied = scriptMock.actualShStringArgs[0]
        assertTrue(applied.startsWith("kubectl apply -f - << 'EOF'"))
        assertTrue(applied.contains("name: official/cockpit"))
        assertTrue(applied.contains('version: "2.5.0-1"'))
        assertTrue(applied.contains("namespace: ecosystem"))
    }

    @Test
    void installDoguWithoutSlashShouldEchoAndNotApply() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")

        // Act
        eco.installDogu("cockpit")

        // Assert
        assertTrue(scriptMock.actualEcho.any { it.contains("Could not install cockpit") })
        assertTrue(scriptMock.actualShStringArgs.isEmpty())
    }

    @Test
    void installDoguWithoutVersionShouldResolveLatestFromRegistry() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.env.REGISTRY_USER = "user"
        scriptMock.env.REGISTRY_PASSWORD = "pass"
        scriptMock.expectedShRetValueForScript.put(
                "curl -s https://registry.cloudogu.com/v2/official/cockpit/tags/list -u user:pass",
                '{"tags":["2.5.0-1","2.5.0-2","2.4.9-3"]}'
        )
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]

        // Act
        eco.installDogu("official/cockpit")

        // Assert
        String applied = scriptMock.actualShStringArgs[0]
        assertTrue(applied.contains('version: "2.5.0-2"'))
    }

    @Test
    void installDoguFromNonOfficialNamespaceShouldSplitNameAndNamespace() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]

        // Act
        eco.installDogu("swaggerui/plantuml", "2025.4-1")

        // Assert
        assertEquals(1, scriptMock.actualShStringArgs.size())
        String applied = scriptMock.actualShStringArgs[0]
        assertTrue(applied.contains("  name: plantuml\n"))
        assertTrue(applied.contains("  name: swaggerui/plantuml\n"))
        assertTrue(applied.contains('version: "2025.4-1"'))
        assertTrue(applied.contains("namespace: ecosystem"))
    }

    @Test
    void installDoguWithoutVersionShouldQueryRegistryOfNonOfficialNamespace() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.env.REGISTRY_USER = "user"
        scriptMock.env.REGISTRY_PASSWORD = "pass"
        scriptMock.expectedShRetValueForScript.put(
                "curl -s https://registry.cloudogu.com/v2/swaggerui/plantuml/tags/list -u user:pass",
                '{"tags":["2024.9-1","2025.4-1","2025.2-3"]}'
        )
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]

        // Act
        eco.installDogu("swaggerui/plantuml")

        // Assert
        String applied = scriptMock.actualShStringArgs[0]
        assertTrue(applied.contains("  name: swaggerui/plantuml\n"))
        assertTrue(applied.contains('version: "2025.4-1"'))
    }

    @Test
    void installDoguWithoutVersionShouldPickLatestRedmineNumerically() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.env.REGISTRY_USER = "user"
        scriptMock.env.REGISTRY_PASSWORD = "pass"
        // "5.1.10-1" sorts before "5.1.9-3" as plain strings, "latest" matches no version pattern
        scriptMock.expectedShRetValueForScript.put(
                "curl -s https://registry.cloudogu.com/v2/official/redmine/tags/list -u user:pass",
                '{"tags":["5.1.9-3","latest","5.1.10-1","5.0.12-4"]}'
        )
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]

        // Act
        eco.installDogu("official/redmine")

        // Assert
        String applied = scriptMock.actualShStringArgs[0]
        assertTrue(applied.contains("  name: redmine\n"))
        assertTrue(applied.contains("  name: official/redmine\n"))
        assertTrue(applied.contains('version: "5.1.10-1"'))
    }

    @Test
    void installDoguWithoutVersionShouldFailWhenRegistryHasNoRealVersionTags() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.env.REGISTRY_USER = "user"
        scriptMock.env.REGISTRY_PASSWORD = "pass"
        scriptMock.expectedShRetValueForScript.put(
                "curl -s https://registry.cloudogu.com/v2/official/redmine/tags/list -u user:pass",
                '{"tags":["latest"]}'
        )
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]

        // Act + Assert
        RuntimeException ex = assertThrows(RuntimeException) {
            eco.installDogu("official/redmine")
        }
        assertTrue(ex.message.contains("Could not resolve latest released version"))
    }

    @Test
    void waitForDoguShouldReturnOnceAvailable() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]
        eco.coder_workspace = "test-mn-abc"
        scriptMock.expectedShRetValueForScript.put(
                'coder ssh test-mn-abc "kubectl get dogus --namespace=ecosystem cockpit -o jsonpath=\'{.status.health}\'"',
                "available"
        )

        // Act
        eco.waitForDogu("cockpit")

        // Assert
        assertEquals(1, scriptMock.actualShMapArgs.size())
    }

    @Test
    void waitForDoguShouldRethrowOnBuildAbort() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]
        eco.coder_workspace = "test-mn-abc"
        scriptMock.expectedShCommandToThrow.put(
                'coder ssh test-mn-abc "kubectl get dogus --namespace=ecosystem cockpit -o jsonpath=\'{.status.health}\'"',
                new InterruptedException("build aborted")
        )

        // Act + Assert
        assertThrows(InterruptedException) {
            eco.waitForDogu("cockpit")
        }
    }

    @Test
    void waitForDoguShouldFailAfterTwentyMinutes() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]
        eco.coder_workspace = "test-mn-abc"
        scriptMock.expectedDefaultShRetValue = "unavailable"

        // Act + Assert
        RuntimeException ex = assertThrows(RuntimeException) {
            eco.waitForDogu("cockpit")
        }

        assertTrue(ex.message.contains("did not become healthy within 20 minutes"))
        // 120 attempts * 10s = 1200s = 20 minutes, matching EcoSystem's cesapp --timeout 1200
        assertEquals(120, scriptMock.actualShMapArgs.size())
    }

    @Test
    void purgeDoguShouldDeleteDoguCR() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]

        // Act
        eco.purgeDogu("cockpit")

        // Assert
        assertTrue(scriptMock.actualShStringArgs.contains("kubectl delete dogu cockpit --namespace=ecosystem --ignore-not-found "))
    }

    @Test
    void purgeDoguShouldPassThroughParameters() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]

        // Act
        eco.purgeDogu("cockpit", "--grace-period=0")

        // Assert
        assertTrue(scriptMock.actualShStringArgs.contains("kubectl delete dogu cockpit --namespace=ecosystem --ignore-not-found --grace-period=0"))
    }

    @Test
    void restartDoguShouldUseConfiguredNamespace() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "my-ces"]
        eco.coder_workspace = "test-mn-abc"
        scriptMock.expectedShRetValueForScript.put(
                'coder ssh test-mn-abc "kubectl get dogus --namespace=my-ces cockpit -o jsonpath=\'{.status.health}\'"',
                "available"
        )

        // Act
        eco.restartDogu("cockpit")

        // Assert
        String applied = scriptMock.writeFileParams[0].text
        assertTrue(applied.contains("namespace: my-ces"))
        assertTrue(scriptMock.actualShStringArgs.contains("kubectl create -f /tmp/restartDogu.yaml"))
    }

    @Test
    void startDoguShouldBeNoOp() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")

        // Act
        eco.startDogu("cockpit")

        // Assert
        assertTrue(scriptMock.actualShStringArgs.isEmpty())
        assertTrue(scriptMock.actualEcho.any { it.contains("no-op") })
    }

    @Test
    void upgradeDoguWithVersionShouldSetVersionAndBuild() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.jsonFiles.put("dogu.json", new JsonSlurper().parseText('{ "Name": "official/cockpit", "Version": "2.5.0-1" }'))
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")

        // Act
        eco.upgradeDogu("2.5.0-2")

        // Assert
        assertEquals("2.5.0-2", scriptMock.jsonFiles.get("dogu.json").Version)
        assertTrue(scriptMock.actualShStringArgs.contains("make build"))
        assertEquals(20, scriptMock.milliSecondsSleeped, 0)
    }

    @Test
    void waitUntilAvailableShouldPollUntilRedirect() {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]
        eco.coder_workspace = "test-mn-abc"

        scriptMock.expectedShRetValueForScript.put(
                'coder ssh test-mn-abc "kubectl get services --namespace=ecosystem ces-loadbalancer -o jsonpath=\'{.status.loadBalancer.ingress[0].ip}\'"',
                "1.2.3.4"
        )
        scriptMock.expectedShRetValueForScript.put(
                "curl --insecure --silent --connect-timeout 5 --max-time 10 --output /dev/null --write-out '%{http_code}' https://1.2.3.4/cockpit || true",
                "302"
        )

        // Act
        eco.waitUntilAvailable("cockpit")

        // Assert
        assertTrue(scriptMock.actualShMapArgs.contains("curl --insecure --silent --connect-timeout 5 --max-time 10 --output /dev/null --write-out '%{http_code}' https://1.2.3.4/cockpit || true"))
    }

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder()

    // The yamlValue arguments below are written the way gopkg.in/yaml.v3 encodes the password,
    // which k8s-registry-lib uses to write config.yaml of the ldap-config secret.

    @Test
    void runCypressIntegrationTestsShouldPassPlainPasswordWithSedSpecialChars() {
        assertAdminPasswordReachesCypressConfig(')abc&def|ghi', ')abc&def|ghi')
    }

    @Test
    void runCypressIntegrationTestsShouldKeepTrailingSingleQuoteOfPlainPassword() {
        assertAdminPasswordReachesCypressConfig("abc'", "abc'")
    }

    @Test
    void runCypressIntegrationTestsShouldKeepLeadingSingleQuote() {
        assertAdminPasswordReachesCypressConfig("'''abc'", "'abc")
    }

    @Test
    void runCypressIntegrationTestsShouldUndoubleSingleQuoteInSingleQuotedPassword() {
        assertAdminPasswordReachesCypressConfig("'!a''b'", "!a'b")
    }

    @Test
    void runCypressIntegrationTestsShouldEscapeBackslashForTypeScript() {
        assertAdminPasswordReachesCypressConfig('a\\b', 'a\\b')
    }

    @Test
    void runCypressIntegrationTestsShouldEscapeDoubleQuoteForTypeScript() {
        assertAdminPasswordReachesCypressConfig('a"b', 'a"b')
    }

    @Test
    void runCypressIntegrationTestsShouldKeepPasswordThatLooksLikeDate() {
        assertAdminPasswordReachesCypressConfig('1234-56-78', '1234-56-78')
    }

    static class StopBeforeCypressRun extends RuntimeException {}

    private void assertAdminPasswordReachesCypressConfig(String yamlValue, String password) {
        // Arrange
        ScriptMock scriptMock = new ScriptMock()
        MultiNodeEcoSystem eco = new MultiNodeEcoSystem(scriptMock, "gcloudCreds", "coderCreds")
        eco.currentConfig = [namespace: "ecosystem"]
        eco.coder_workspace = "test-mn-abc"
        scriptMock.expectedShRetValueForScript.put(
                'coder ssh test-mn-abc "kubectl get services --namespace=ecosystem ces-loadbalancer -o jsonpath=\'{.status.loadBalancer.ingress[0].ip}\'"',
                "1.2.3.4"
        )
        scriptMock.expectedShRetValueForScript.put(
                'coder ssh test-mn-abc "kubectl get secret ldap-config -n ecosystem -o jsonpath=\'{.data.config\\.yaml}\' | base64 --decode"',
                "admin_password: " + yamlValue + "\n"
        )
        scriptMock.expectedShRetValueForScript.put(
                'coder ssh test-mn-abc "kubectl get configmap ldap-config -n ecosystem -o jsonpath=\'{.data.config\\.yaml}\' | grep \'^admin_username:\' | cut -d\':\' -f2 | xargs"',
                "admin\n"
        )
        // The Cypress run itself isn't under test, so stop at its first command.
        scriptMock.expectedShCommandToThrow.put("rm -rf integrationTests/cypress/videos", new StopBeforeCypressRun())

        File cypressConfig = new File(tmp.newFolder("integrationTests"), "cypress.config.ts")
        cypressConfig.text = '''export default defineConfig({
  e2e: {
    baseUrl: "https://old",
    env: {
      "AdminUsername": "old",
      "AdminPassword": "old",
      "AdminGroup": "old",
    },
  },
});
'''

        // Act
        assertThrows(StopBeforeCypressRun) { eco.runCypressIntegrationTests() }

        Map<String, String> env = scriptMock.getActualWithEnv().collectEntries { String e -> e.split('=', 2) as List }
        String configRewrite = scriptMock.actualShStringArgs.find { it.contains('AdminPassword') }
        ProcessBuilder bash = new ProcessBuilder("bash", "-c", configRewrite).directory(tmp.root).redirectErrorStream(true)
        bash.environment().putAll(env)
        Process process = bash.start()
        String output = process.inputStream.text
        assertEquals("config rewrite failed: " + output, 0, process.waitFor())

        // Assert
        assertEquals("password handed to the config rewrite", password, env.ADMIN_PW)
        String tsLiteral = '"' + password.replace('\\', '\\\\').replace('"', '\\"') + '"'
        String passwordLine = cypressConfig.readLines().find { it.contains('"AdminPassword"') }.trim()
        assertEquals('"AdminPassword": ' + tsLiteral + ',', passwordLine)
    }
}
