package com.cloudogu.ces.dogubuildlib

import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.junit.MockitoJUnitRunner
import static org.mockito.Mockito.*
import static org.assertj.core.api.Assertions.*

@RunWith(MockitoJUnitRunner.class)
class CypressTest {

    def mockedScript = [
            echoList              : [],
            echo                  : { args ->
                mockedScript.echoList <<= args
            },
            errorList             : [],
            error                 : { args ->
                mockedScript.errorList <<= args
            },
            shList                : [],
            sh                    : { args ->
                if (args instanceof HashMap && args.script) {
                    mockedScript.shList <<= args.script
                    if (args.returnStdout) {
                        if (args.script == "whoami") {
                            return "jenkins"
                        } else if (args.script == "cat /etc/passwd | grep jenkins") {
                            return "jenkins:x:1000:1000::/home/jenkins:/bin/sh"
                        }
                        return args.script
                    }
                }
                mockedScript.shList <<= args
                return ""
            },
            junitConfig           : [:],
            junit                 : { args ->
                mockedScript.junitConfig <<= args
            },
            archiveArtifactsConfig: [[:]],
            archiveArtifacts      : { args ->
                mockedScript.archiveArtifactsConfig <<= args
            },
            writenFileInfo        : [:],
            writeFile             : { args ->
                mockedScript.writenFileInfo <<= args
            },
            pwdCalled             : 0,
            pwd                   : { ->
                mockedScript.pwdCalled++
                return "/home/jenkins"
            },
            timeoutInfo           : [],
            timeout               : { args, Closure c ->
                mockedScript.timeoutInfo <<= args
                c.call()
            },
            docker                : [
                    dockerUsedImage: "",
                    image          : { args ->
                        mockedScript.docker.dockerUsedImage = args
                        return mockedScript.docker
                    },
                    dockerArgs     : "",
                    inside         : { args, Closure c ->
                        mockedScript.docker.dockerArgs = args
                        c.call()
                    },
            ]
    ]

    @Mock
    EcoSystem ecoSystem


    @Test
    void testDefaultConfig() {
        // given
        //when
        Cypress cypress = new Cypress(mockedScript)

        // then
        assert cypress.config == Cypress.defaultIntegrationTestsConfig
    }

    @Test
    void testMergeConfig() {
        // given
        def config = [
                "enableVideo"      : false,
                "enableScreenshots": false]

        // when
        Cypress cypress = new Cypress(mockedScript, config)

        // then
        assert cypress.config != Cypress.defaultIntegrationTestsConfig
        assert cypress.config.enableVideo != Cypress.defaultIntegrationTestsConfig.enableVideo
        assert cypress.config.enableScreenshots != Cypress.defaultIntegrationTestsConfig.enableScreenshots
    }

    @Test
    void testPreWork() {
        // given
        Cypress cypress = new Cypress(mockedScript)

        // when
        cypress.preTestWork()

        // then
        assert mockedScript.echoList[0] == "cleaning up previous test results..."
        assert mockedScript.shList[0] == "rm -rf integrationTests/cypress/videos"
        assert mockedScript.shList[1] == "rm -rf integrationTests/cypress/screenshots"
        assert mockedScript.shList[2] == "rm -rf integrationTests/cypress-reports"
    }

    @Test
    void testPreWorkWithArtifactPathPrefix() {
        // given
        Cypress cypress = new Cypress(mockedScript, [artifactPathPrefix: "classic"])

        // when
        cypress.preTestWork()

        // then
        assert mockedScript.echoList[0] == "cleaning up previous test results..."
        assert mockedScript.shList[0] == "rm -rf integrationTests/classic/cypress/videos"
        assert mockedScript.shList[1] == "rm -rf integrationTests/classic/cypress/screenshots"
        assert mockedScript.shList[2] == "rm -rf integrationTests/cypress-reports"
    }

    @Test
    void testAchieveArtifactsWithEmptyConfig() {
        // given
        def config = [:]
        Cypress cypress = new Cypress(mockedScript, config)

        // when
        cypress.archiveVideosAndScreenshots()

        // then
        assert mockedScript.echoList[0] == "archiving videos and screenshots from test execution..."
        assert mockedScript.junitConfig.allowEmptyResults == true
        assert mockedScript.junitConfig.testResults == "integrationTests/cypress-reports/TEST-*.xml"
        assert mockedScript.archiveArtifactsConfig[1].allowEmptyArchive == true
        assert mockedScript.archiveArtifactsConfig[1].artifacts == "integrationTests/cypress/videos/**/*.mp4"
        assert mockedScript.archiveArtifactsConfig[2].allowEmptyArchive == true
        assert mockedScript.archiveArtifactsConfig[2].artifacts == "integrationTests/cypress/screenshots/**/*.png"
    }

    @Test
    void testAchieveArtifactsWithNoVideoAndScreenshots() {
        // given
        def config = [
                "enableVideo"      : false,
                "enableScreenshots": false]
        Cypress cypress = new Cypress(mockedScript, config)

        // when
        cypress.archiveVideosAndScreenshots()

        // then
        assert mockedScript.echoList[0] == "archiving videos and screenshots from test execution..."
        assert mockedScript.junitConfig.allowEmptyResults == true
        assert mockedScript.junitConfig.testResults == "integrationTests/cypress-reports/TEST-*.xml"
        assert mockedScript.archiveArtifactsConfig.size() == 1
    }

    @Test
    void testAchieveArtifactsWithOnlyScreenshots() {
        // given
        def config = [
                "enableVideo": false]
        Cypress cypress = new Cypress(mockedScript, config)

        // when
        cypress.archiveVideosAndScreenshots()

        // then
        assert mockedScript.echoList[0] == "archiving videos and screenshots from test execution..."
        assert mockedScript.junitConfig.allowEmptyResults == true
        assert mockedScript.junitConfig.testResults == "integrationTests/cypress-reports/TEST-*.xml"
        assert mockedScript.archiveArtifactsConfig.size() == 2
        assert mockedScript.archiveArtifactsConfig[1].allowEmptyArchive == true
        assert mockedScript.archiveArtifactsConfig[1].artifacts == "integrationTests/cypress/screenshots/**/*.png"
    }

    @Test
    void testAchieveArtifactsWithArtifactPathPrefix() {
        // given
        def config = [artifactPathPrefix: "multinode"]
        Cypress cypress = new Cypress(mockedScript, config)

        // when
        cypress.archiveVideosAndScreenshots()

        // then
        assert mockedScript.archiveArtifactsConfig[1].artifacts == "integrationTests/multinode/cypress/videos/**/*.mp4"
        assert mockedScript.archiveArtifactsConfig[2].artifacts == "integrationTests/multinode/cypress/screenshots/**/*.png"
    }

    @Test
    void testRunCypressIntegrationTestsWithArtifactPathPrefix() {
        // given
        Cypress cypress = new Cypress(mockedScript, [artifactPathPrefix: "classic"])
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        // when
        cypress.runIntegrationTests(ecoSystem)

        // then
        assert mockedScript.shList[2].contains(" --config screenshotOnRunFailure=true,video=true,screenshotsFolder=classic/cypress/screenshots,videosFolder=classic/cypress/videos")
    }

    @Test
    void testReadJenkinsUserFromEtcPasswd() {
        // given
        Cypress cypress = new Cypress(mockedScript)

        // when
        def value = cypress.readJenkinsUserFromEtcPasswd()

        // then
        assert value == "jenkins:x:1000:1000::/home/jenkins:/bin/sh"
        assert mockedScript.shList[0] == "whoami"
        assert mockedScript.shList[1] == "cat /etc/passwd | grep jenkins"
    }

    @Test
    void testReadJenkinsUserFromEtcPasswdCutOffAfterGroupId() {
        // given
        Cypress cypress = new Cypress(mockedScript)
        def etcPasswd = "test:x:900:1001::/home/test:/bin/sh"
        def expectedValue = "test:x:900:1001:"

        // when
        def value = cypress.readJenkinsUserFromEtcPasswdCutOffAfterGroupId(etcPasswd)

        // then
        assert value == expectedValue
    }

    @Test
    void testFailReadJenkinsUserFromEtcPasswdCutOffAfterGroupId() {
        // given
        Cypress cypress = new Cypress(mockedScript)
        def etcPasswd = "This is an invalid input"
        def expectedError = "/etc/passwd entry for current user does not match user:x:uid:gid:"

        // when
        def value = cypress.readJenkinsUserFromEtcPasswdCutOffAfterGroupId(etcPasswd)

        // then
        assert mockedScript.errorList[0] == expectedError
        assert value == ""
    }

    @Test
    void testWritePasswd() {
        // given
        Cypress cypress = new Cypress(mockedScript)

        // when
        cypress.writePasswd()

        // then
        assert mockedScript.shList[0] == "whoami"
        assert mockedScript.shList[1] == "cat /etc/passwd | grep jenkins"
        assert mockedScript.pwdCalled == 1
        assert mockedScript.writenFileInfo.file == ".jenkins/etc/passwd"
        assert mockedScript.writenFileInfo.text == "jenkins:x:1000:1000::/home/jenkins:/bin/sh"
    }

    @Test
    void testRunCypressIntegrationTests() {
        // given
        Cypress cypress = new Cypress(mockedScript)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        // when
        cypress.runIntegrationTests(ecoSystem)

        // then
        assert mockedScript.timeoutInfo.time == [15]
        assert mockedScript.timeoutInfo.unit == ["MINUTES"]
        assert mockedScript.shList[0] == "whoami"
        assert mockedScript.shList[1] == "cat /etc/passwd | grep jenkins"
        assert mockedScript.pwdCalled == 2
        assert mockedScript.writenFileInfo.file == ".jenkins/etc/passwd"
        assert mockedScript.writenFileInfo.text == "jenkins:x:1000:1000::/home/jenkins:/bin/sh"
        assert mockedScript.docker.dockerUsedImage == Cypress.defaultIntegrationTestsConfig.cypressImage
        assert mockedScript.docker.dockerArgs == "--ipc=host -e CYPRESS_BASE_URL=https://192.168.56.2 --entrypoint='' -v /home/jenkins/.jenkins/etc/passwd:/etc/passwd:ro "
        assert mockedScript.shList[2].contains("cd integrationTests/ && rm -rf node_modules && yarn install && yarn cypress run -q --headless --config screenshotOnRunFailure=true,video=true --reporter junit --reporter-options mochaFile=cypress-reports/")
    }

    //--ipc=host -e CYPRESS_BASE_URL=https://192.168.56.2 --entrypoint='' -v /home/jenkins/.jenkins/etc/passwd:/etc/passwd:ro
    //--ipc=host -e CYPRESS_BASE_URL=https://192.168.56.2 --entrypoint='' -v /home/jenkins/.jenkins/etc/passwd:/etc/passwd:ro
    @Test
    void testRunCypressIntegrationTestsWithCustomConfig() {
        // given
        String expectedImage = "cypress/base:1.0.0"
        boolean expectedRecordScreenshot = false
        boolean expectedRecordVideo = false
        int expectedTimeoutInMinutes = 10
        String expectedCypressArgs = "-e NEW_ENVIRONMENT_VARIABLE='TestContent'"
        String expectedDockerArgs = "--testArg"
        def config = [
                "cypressImage"         : expectedImage,
                "enableVideo"          : expectedRecordVideo,
                "enableScreenshots"    : expectedRecordScreenshot,
                "timeoutInMinutes"     : expectedTimeoutInMinutes,
                "additionalDockerArgs" : expectedDockerArgs,
                "additionalCypressArgs": expectedCypressArgs
        ]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        // when
        cypress.runIntegrationTests(ecoSystem)

        // then
        assert mockedScript.timeoutInfo.time == [expectedTimeoutInMinutes]
        assert mockedScript.timeoutInfo.unit == ["MINUTES"]
        assert mockedScript.shList[0] == "whoami"
        assert mockedScript.shList[1] == "cat /etc/passwd | grep jenkins"
        assert mockedScript.pwdCalled == 2
        assert mockedScript.writenFileInfo.file == ".jenkins/etc/passwd"
        assert mockedScript.writenFileInfo.text == "jenkins:x:1000:1000::/home/jenkins:/bin/sh"
        assert mockedScript.docker.dockerUsedImage == expectedImage
        assert mockedScript.docker.dockerArgs == "--ipc=host -e CYPRESS_BASE_URL=https://192.168.56.2 --entrypoint='' -v /home/jenkins/.jenkins/etc/passwd:/etc/passwd:ro ${expectedDockerArgs}"
        assert mockedScript.shList[2].contains("cd integrationTests/ && rm -rf node_modules && yarn install && yarn cypress run -q --headless")
        assert mockedScript.shList[2].contains(" --reporter junit --reporter-options mochaFile=cypress-reports/")
        assert mockedScript.shList[2].contains(" --config screenshotOnRunFailure=${expectedRecordScreenshot},video=${expectedRecordVideo}")
        assert mockedScript.shList[2].contains(" ${expectedCypressArgs}")
    }

    @Test
    void testRunCypressIntegrationTestsWithAdditionalEnv() {
        // given
        def config = [additionalCypressEnv: [TAGS: "not @ignore", SOME_OTHER_VAR: "someValue"]]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        // when
        cypress.runIntegrationTests(ecoSystem)

        // then
        // Values are single-quoted to survive shell word-splitting on spaces.
        assert mockedScript.shList[2].contains(" --env TAGS='not @ignore',SOME_OTHER_VAR='someValue'")
    }

    @Test
    void testRunCypressIntegrationTestsWithAdditionalEnvEscapesSingleQuotes() {
        // given
        def config = [additionalCypressEnv: [TAGS: "it's @ignore"]]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        // when
        cypress.runIntegrationTests(ecoSystem)

        // then
        assert mockedScript.shList[2].contains(" --env TAGS='it'\\''s @ignore'")
    }

    @Test
    void testRunCypressIntegrationTestsWithoutAdditionalEnvOmitsEnvFlag() {
        // given
        Cypress cypress = new Cypress(mockedScript)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        // when
        cypress.runIntegrationTests(ecoSystem)

        // then
        assert !mockedScript.shList[2].contains(" --env ")
    }

    @Test
    void testTagsBecomeEnvBeforeCypress1517() {
        def config = [cypressImage: "cypress/included:13.17.0", tags: "not @ignore"]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        cypress.runIntegrationTests(ecoSystem)

        // Lowercase for preprocessor v25 and above, uppercase for older ones.
        assert mockedScript.shList[2].contains(" --env tags='not @ignore',TAGS='not @ignore' ")
        assert !mockedScript.shList[2].contains("--expose")
    }

    @Test
    void testTagsBecomeExposeFromCypress1517() {
        def config = [cypressImage: "cypress/included:15.17.0", tags: "not @ignore", additionalCypressEnv: [OTHER: "x"]]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        cypress.runIntegrationTests(ecoSystem)

        assert mockedScript.shList[2].contains(" --env OTHER='x' --expose tags='not @ignore'")
        assert !mockedScript.shList[2].contains("TAGS=")
    }

    @Test
    void testTagsWinOverAdditionalEnv() {
        def config = [cypressImage: "cypress/included:13.17.0", tags: "not @ignore", additionalCypressEnv: [TAGS: "@other", OTHER: "x"]]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        cypress.runIntegrationTests(ecoSystem)

        assert mockedScript.shList[2].contains(" --env TAGS='not @ignore',OTHER='x',tags='not @ignore' ")
    }

    @Test
    void testAdditionalConfigIsMergedAndLibraryValuesWin() {
        def config = [additionalCypressConfig: [video: true, defaultCommandTimeout: 10000], enableVideo: false]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        cypress.runIntegrationTests(ecoSystem)

        assert mockedScript.shList[2].contains(" --config video=false,defaultCommandTimeout=10000,screenshotOnRunFailure=true ")
    }

    @Test
    void testAdditionalArgsRepeatingConfigOnlyWarns() {
        def config = [additionalCypressArgs: "--config video=true"]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        cypress.runIntegrationTests(ecoSystem)

        assert mockedScript.errorList.isEmpty()
        assert mockedScript.echoList.any { it.startsWith("WARNING: additionalCypressArgs contains --config") }
        assert mockedScript.shList[2].endsWith(" --config video=true")
    }

    // backup's call on develop (dogu-build-lib v4.2.0): the command line must stay as it was before the
    // tags and additionalCypressConfig options.
    @Test
    void testExistingConfigInAdditionalArgsKeepsTheCommandLine() {
        def config = [cypressImage         : "cypress/included:13.17.0",
                      additionalCypressArgs: "--config '{\"specPattern\":[\"cypress/e2e/unhappy_path/*\"], \"excludeSpecPattern\":[]}'"]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        cypress.runIntegrationTests(ecoSystem)

        assert mockedScript.errorList.isEmpty()
        String command = mockedScript.shList[2].toString().replaceFirst(/TEST-[0-9a-f-]+-/, "TEST-<id>-")
        assert command == "cd integrationTests/ && rm -rf node_modules && yarn install && yarn cypress run -q --headless" +
                " --config screenshotOnRunFailure=true,video=true" +
                " --reporter junit --reporter-options mochaFile=cypress-reports/TEST-<id>-[hash].xml" +
                " --config '{\"specPattern\":[\"cypress/e2e/unhappy_path/*\"], \"excludeSpecPattern\":[]}'"
    }

    @Test
    void testAdditionalArgsMayUseEnvWhenTheLibrarySetsNone() {
        def config = [additionalCypressArgs: "-e NEW_ENVIRONMENT_VARIABLE='TestContent'"]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        cypress.runIntegrationTests(ecoSystem)

        assert mockedScript.errorList.isEmpty()
        assert mockedScript.echoList.isEmpty()
        assert mockedScript.shList[2].contains(" -e NEW_ENVIRONMENT_VARIABLE='TestContent'")
    }

    @Test
    void testAdditionalArgsRepeatingEnvWarnsWhenTheLibrarySetsIt() {
        def config = [tags: "not @ignore", additionalCypressArgs: "-e OTHER=x"]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        cypress.runIntegrationTests(ecoSystem)

        assert mockedScript.errorList.isEmpty()
        assert mockedScript.echoList.any { it.startsWith("WARNING: additionalCypressArgs contains --env") }
    }

    @Test
    void testAdditionalArgsRepeatingExposeWarnsWhenTheLibrarySetsIt() {
        def config = [cypressImage: "cypress/included:16.0.1", tags: "not @ignore", additionalCypressArgs: "--expose a=b"]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        cypress.runIntegrationTests(ecoSystem)

        assert mockedScript.errorList.isEmpty()
        assert mockedScript.echoList.any { it.startsWith("WARNING: additionalCypressArgs contains --expose") }
    }

    @Test
    void testConflictingCypressArgKnowsAllFlagForms() {
        assert Cypress.conflictingCypressArg("-c video=true", false, false) == "--config"
        assert Cypress.conflictingCypressArg("--config=video=true", false, false) == "--config"
        assert Cypress.conflictingCypressArg("--env=A=b", true, false) == "--env"
        assert Cypress.conflictingCypressArg("--env=A=b", false, false) == null
        assert Cypress.conflictingCypressArg('-x "tags=not @ignore"', false, true) == "--expose"
        assert Cypress.conflictingCypressArg('-x "tags=not @ignore"', false, false) == null
        assert Cypress.conflictingCypressArg("--browser chrome\t-c\nvideo=true", false, false) == "--config"
    }

    @Test
    void testAdditionalConfigQuotesValuesTheShellWouldSplit() {
        def config = [additionalCypressConfig: [userAgent: "Mozilla/5.0 (X11; Linux)", defaultCommandTimeout: 10000]]
        Cypress cypress = new Cypress(mockedScript, config)
        when(ecoSystem.getExternalIP()).thenReturn("192.168.56.2")

        cypress.runIntegrationTests(ecoSystem)

        assert mockedScript.shList[2].contains(" --config userAgent='Mozilla/5.0 (X11; Linux)',defaultCommandTimeout=10000,screenshotOnRunFailure=true,video=true ")
    }

    @Test
    void testAdditionalConfigMustNotSetTheArtifactFolders() {
        def config = [additionalCypressConfig: [videosFolder: "out/videos"]]
        Cypress cypress = new Cypress(mockedScript, config)

        cypress.runIntegrationTests(ecoSystem)

        assert mockedScript.errorList.size() == 1
        assert mockedScript.errorList[0].contains("videosFolder")
        // Fails before the timeout, so no image is pulled.
        assert mockedScript.timeoutInfo.isEmpty()
        assert mockedScript.shList.isEmpty()
    }

    @Test
    void testSupportsExpose() {
        assert !Cypress.supportsExpose("cypress/included:13.17.0")
        assert !Cypress.supportsExpose("cypress/included:15.16.9")
        assert Cypress.supportsExpose("cypress/included:15.17.0")
        assert Cypress.supportsExpose("cypress/included:16.0.0")
        assert Cypress.supportsExpose("cypress/included:cypress-15.17.0-node-22.18.0-chrome-139.0.7258.154-1-ff-142.0.1-edge-139.0.3405.125-1")
        assert !Cypress.supportsExpose("cypress/included:cypress-13.17.0-node-22.11.0-chrome-131.0.6778.85-1-ff-133.0-edge-131.0.2903.70-1")
        assert !Cypress.supportsExpose("cypress/included:16.0.0@sha256:0123abcd")
        assert Cypress.supportsExpose("registry.example.com:5000/cypress/included:16.2.0")
        assert !Cypress.supportsExpose("cypress/included:latest")
        assert !Cypress.supportsExpose("cypress/included")
    }

    @Test
    void test_Cypress_updateCypressConfiguration_noCypressAvailable() {
        // given
        ScriptMock scriptMock = new ScriptMock()
        Cypress cypress = new Cypress(scriptMock)
        Vagrant vagrantMock = mock(Vagrant.class)

        // when
        cypress.updateCypressConfiguration(vagrantMock)

        // then
        assertThat(scriptMock.actualEcho).isEmpty()
        assertThat(scriptMock.existingFiles).isEmpty()
        assertThat(scriptMock.actualShMapArgs).isEmpty()
        assertThat(scriptMock.actualShStringArgs).isEmpty()
    }

    @Test
    void test_Cypress_updateCypressConfiguration_with_cypress_json() {
        // given
        def cypressJson = [
                "baseUrl": "https://192.168.56.2",
                "env"    : [
                        "DoguName"       : "jenkins",
                        "MaxLoginRetries": 3,
                        "AdminUsername"  : "ces-admin",
                        "AdminPassword"  : "Ecosystem2016!",
                        "AdminGroup"     : "CesAdministrators"
                ]
        ]
        ScriptMock scriptMock = new ScriptMock()
        scriptMock.existingFiles.add("integrationTests/cypress.json")
        scriptMock.jsonFiles.put("integrationTests/cypress.json", cypressJson)
        scriptMock.files.put("integrationTests/cypress.json", cypressJson.toString())

        Cypress cypress = new Cypress(scriptMock)

        def vagrantMock = mock(Vagrant.class)
        doReturn("myNewAdminGroupYeah").when(vagrantMock).sshOut("etcdctl get /config/_global/admin_group")

        // when
        cypress.updateCypressConfiguration(vagrantMock)

        // then
        assertThat(scriptMock.writeFileParams.get(0)["text"]).isEqualTo("[baseUrl:https://192.168.56.2, env:[DoguName:jenkins, MaxLoginRetries:3, AdminUsername:ces-admin, AdminPassword:Ecosystem2016!, AdminGroup:myNewAdminGroupYeah]]")

        verify(vagrantMock).sshOut("etcdctl get /config/_global/admin_group")
        verifyNoMoreInteractions(vagrantMock)
    }

    @Test
    void test_Cypress_updateCypressConfiguration_cypress_without_cypress_json() {
        // given
        ScriptMock scriptMock = new ScriptMock()
        Cypress cypress = new Cypress(scriptMock)
        def vagrantMock = mock(Vagrant.class)

        doReturn("myNewAdminGroupYeah").when(vagrantMock).sshOut("etcdctl get /config/_global/admin_group")

        // when
        cypress.updateCypressConfiguration(vagrantMock)

        // then
        def expectedEnvFileContent = "{\"AdminGroup\":  \"myNewAdminGroupYeah\"}"
        assertThat(scriptMock.writeFileParams.get(0)["text"].toString()).isEqualTo(expectedEnvFileContent)
        verify(vagrantMock).sshOut("etcdctl get /config/_global/admin_group")
        verifyNoMoreInteractions(vagrantMock)
    }
}
