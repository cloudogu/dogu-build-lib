package com.cloudogu.ces.dogubuildlib

import com.cloudbees.groovy.cps.NonCPS

class Cypress {

    def script
    public static def defaultIntegrationTestsConfig = [
            cypressImage         : "cypress/included:7.1.0",
            enableVideo          : true,
            enableScreenshots    : true,
            timeoutInMinutes     : 15,
            additionalDockerArgs : "",
            // Should not contain --config/-c, and no --env/-e or --expose/-x where the library sets them itself:
            // Cypress keeps only the last of a repeated flag, so the run logs a warning. Use the map options below instead.
            additionalCypressArgs: "",
            // Cucumber tag filter for @badeball/cypress-cucumber-preprocessor, e.g. "not @ignore". From preprocessor
            // v27 on, Cypress 15.17 and above read it from --expose, older ones from --env. So the library passes
            // --expose tags=... from Cypress 15.17 on (by the version in cypressImage), else --env tags=...,TAGS=...:
            // preprocessor v25 and above read only lowercase, older versions and the old cypress-cucumber-preprocessor
            // uppercase. A dogu on Cypress 15.17 or above with a preprocessor below v27 gets no tag filter.
            tags                 : "",
            // Extra --config values. The library's own (screenshotOnRunFailure, video) win. screenshotsFolder and
            // videosFolder fail the run: the library cleans and archives only its own folders, see artifactPathPrefix.
            additionalCypressConfig: [:],
            // Extra --env values to pass to cypress (e.g. [BASE_PATH: "/nexus"]); tags from the tags option win.
            // Use this rather than embedding another --env flag in additionalCypressArgs.
            // Cypress's CLI does not merge repeated --env flags, only the last one wins!
            additionalCypressEnv : [:],
            // Optional subdirectory prefix for videos/screenshots (e.g. "classic", "multinode").
            // Needed when multiple branches call archiveVideosAndScreenshots() with the same
            // artifact glob pattern within the same build - Jenkins' archiveArtifacts stores
            // artifacts in one flat, build-level namespace keyed by that path string regardless
            // of which workspace produced the file, so same-named artifacts from different
            // branches silently overwrite each other without this.
            artifactPathPrefix   : ""
    ]
    def config

    Cypress(script, config = [:]) {
        this.script = script
        // Merge default config with the one passed as parameter
        this.config = [:]
        this.config << defaultIntegrationTestsConfig
        this.config << config
    }

    /**
     * Runs all the integration tests with cypress.
     */
    void runIntegrationTests(EcoSystem ecoSystem) {
        // Checked before the timeout, so a config mistake fails before the image pull.
        Map additionalConfig = this.config.additionalCypressConfig ?: [:]
        List<String> folderKeys = []
        for (String key : ["screenshotsFolder", "videosFolder"]) {
            if (additionalConfig.containsKey(key)) {
                folderKeys << key
            }
        }
        if (folderKeys) {
            script.error("additionalCypressConfig must not set ${folderKeys.join(', ')}: the library cleans and archives " +
                    "only its own folders. Use artifactPathPrefix instead.")
            return
        }
        String tags = this.config.tags ?: ""
        boolean exposeTags = tags && supportsExpose(this.config.cypressImage.toString())
        Map cypressEnv = [:]
        cypressEnv << (this.config.additionalCypressEnv ?: [:])
        if (tags && !exposeTags) {
            cypressEnv.tags = tags
            cypressEnv.TAGS = tags
        }
        String conflict = conflictingCypressArg(this.config.additionalCypressArgs.toString(), cypressEnv as boolean, exposeTags)
        // A warning for now: admin, backup and portainer pass --config in additionalCypressArgs, with JSON
        // arrays that additionalCypressConfig can't express yet. Failing here would break them.
        if (conflict) {
            script.echo("WARNING: additionalCypressArgs contains ${conflict}, which the library sets itself. Cypress " +
                    "keeps only the last one, so the library's ${conflict} is lost. Use additionalCypressConfig, " +
                    "additionalCypressEnv or tags instead. A future major release will fail here.")
        }

        script.timeout(time: this.config.timeoutInMinutes, unit: "MINUTES") {
            // Yarn requires a user to download their dependencies and cacheable content.
            String passwdPath = writePasswd()
            String externalIP = ecoSystem.getExternalIP()

            // Create args for the docker run
            String dockerArgs = "--ipc=host"
            dockerArgs <<= " -e CYPRESS_BASE_URL=https://${externalIP}"
            dockerArgs <<= " --entrypoint=''"
            dockerArgs <<= " -v ${script.pwd()}/${passwdPath}:/etc/passwd:ro"
            dockerArgs <<= " " + this.config.additionalDockerArgs
            script.docker.image(this.config.cypressImage)
                    .inside(dockerArgs) {
                        // Create args for the cypress run
                        def runID = UUID.randomUUID().toString()
                        String cypressRunArgs = "-q"
                        cypressRunArgs <<= " --headless"
                        // Cypress's CLI doesn't merge repeated --config flags - only the last one
                        // survives - so this needs to be one combined flag, especially now that
                        // screenshotsFolder/videosFolder can be added below.
                        // Extra values first, so the library's own overwrite them.
                        Map cypressConfig = [:]
                        cypressConfig << additionalConfig
                        cypressConfig << [
                                screenshotOnRunFailure: this.config.enableScreenshots,
                                video                 : this.config.enableVideo,
                        ]
                        if (this.config.artifactPathPrefix) {
                            cypressConfig.screenshotsFolder = "${this.config.artifactPathPrefix}/cypress/screenshots"
                            cypressConfig.videosFolder = "${this.config.artifactPathPrefix}/cypress/videos"
                        }
                        // Iterate keySet() rather than the Map itself - Jenkins' CPS-transformed
                        // Map.collect always routes through callClosureForMapEntry (regardless of
                        // closure arity), which the sandbox rejects.
                        cypressRunArgs <<= " --config " + cypressConfig.keySet().collect { key -> "${key}=" + shellQuoteIfNeeded(cypressConfig[key].toString()) }.join(",")
                        cypressRunArgs <<= " --reporter junit"
                        cypressRunArgs <<= " --reporter-options mochaFile=cypress-reports/TEST-${runID}-[hash].xml"
                        if (cypressEnv) {
                            // Single-quote each value to survive shell word-splitting (e.g. "not @ignore").
                            cypressRunArgs <<= " --env " + cypressEnv.keySet().collect { key -> "${key}=" + singleQuoteWrap(cypressEnv[key].toString()) }.join(",")
                        }
                        if (exposeTags) {
                            cypressRunArgs <<= " --expose tags=" + singleQuoteWrap(tags)
                        }
                        cypressRunArgs <<= " " + this.config.additionalCypressArgs
                        script.sh "cd integrationTests/ && rm -rf node_modules && yarn install && yarn cypress run ${cypressRunArgs}"
                    }
        }
    }

    /**
     * Whether @badeball/cypress-cucumber-preprocessor v27 and above reads the tag filter from --expose: from Cypress
     * 15.17 on. Reads the version from the image tag, plain ("15.17.0") or long ("cypress-15.17.0-node-..."). A tag
     * without a version ("latest") or a digest counts as older.
     */
    @NonCPS
    static boolean supportsExpose(String cypressImage) {
        if (cypressImage.contains("@")) {
            return false
        }
        def version = (cypressImage =~ /:(?:cypress-)?(\d+)\.(\d+)(?:\.\d+)?(?:-[^:\/]*)?$/)
        if (!version.find()) {
            return false
        }
        int major = version.group(1) as int
        int minor = version.group(2) as int
        return major > 15 || (major == 15 && minor >= 17)
    }

    /**
     * The flag in additionalCypressArgs that would replace one the library sets, or null.
     */
    @NonCPS
    static String conflictingCypressArg(String additionalCypressArgs, boolean libraryEnv, boolean libraryExpose) {
        for (String arg : (additionalCypressArgs ?: "").tokenize()) {
            if (arg == "--config" || arg == "-c" || arg.startsWith("--config=")) {
                return "--config"
            }
            if (libraryEnv && (arg == "--env" || arg == "-e" || arg.startsWith("--env="))) {
                return "--env"
            }
            if (libraryExpose && (arg == "--expose" || arg == "-x" || arg.startsWith("--expose="))) {
                return "--expose"
            }
        }
        return null
    }

    /**
     * Single-quotes a --config value only when the shell would split or interpret it, so plain values like booleans
     * and paths keep the command line they had before.
     */
    @NonCPS
    static String shellQuoteIfNeeded(String value) {
        return value ==~ /[A-Za-z0-9_.\/:@%+=-]+/ ? value : singleQuoteWrap(value)
    }

    private static String singleQuoteWrap(String value) {
        return "'" + value.replace("'", "'\\''") + "'"
    }

    /**
     * Achieves the artifacts from the integration test run. Includes the junit report, videos, and screenshots.
     */
    void archiveVideosAndScreenshots() {
        script.echo "archiving videos and screenshots from test execution..."
        script.junit allowEmptyResults: true, testResults: "integrationTests/cypress-reports/TEST-*.xml"
        if (this.config.enableVideo) {
            script.archiveArtifacts artifacts: "${videosDir()}/**/*.mp4", allowEmptyArchive: true
        }
        if (this.config.enableScreenshots) {
            script.archiveArtifacts artifacts: "${screenshotsDir()}/**/*.png", allowEmptyArchive: true
        }
    }

    /**
     * Videos directory, namespaced under artifactPathPrefix when configured (see
     * defaultIntegrationTestsConfig.artifactPathPrefix).
     */
    private String videosDir() {
        String prefix = this.config.artifactPathPrefix ? "${this.config.artifactPathPrefix}/" : ""
        return "integrationTests/${prefix}cypress/videos"
    }

    /**
     * Screenshots directory, namespaced under artifactPathPrefix when configured (see
     * defaultIntegrationTestsConfig.artifactPathPrefix).
     */
    private String screenshotsDir() {
        String prefix = this.config.artifactPathPrefix ? "${this.config.artifactPathPrefix}/" : ""
        return "integrationTests/${prefix}cypress/screenshots"
    }

    /**
     * This method updates the file integrationTests/cypress.json with the currently set admin group.
     *
     * @param vagrant The vagrant instance used to communicate with the EcoSystem. Is required to read the current
     * global admin group from the etcd.
     */
    void updateCypressConfiguration(Vagrant vagrant) {
        def hasCypressJsonFile = script.fileExists('integrationTests/cypress.json')
        def newAdminGroup = vagrant.sshOut "etcdctl get /config/_global/admin_group"
        if (hasCypressJsonFile) {
            def cypressConfig = script.readJSON(file: 'integrationTests/cypress.json')
            def adminGroup = cypressConfig.env.AdminGroup

            script.echo "Changing admin group name in integration test configuration (cypress.json)"
            def cypressConfigString = script.readFile(file: 'integrationTests/cypress.json')
            cypressConfigString = cypressConfigString.replaceAll(adminGroup, newAdminGroup)
            script.writeFile(file: 'integrationTests/cypress.json', text: cypressConfigString)
        } else {
            def adminGroupJson = "{\"AdminGroup\":  \"${newAdminGroup}\"}"
            script.writeFile(file: 'integrationTests/cypress.env.json', text: adminGroupJson)
        }
    }

    /**
     * Performs work before the actual integration tests are performed.
     * Currently removes all previous videos, screenshots, and reports.
     */
    void preTestWork() {
        script.echo "cleaning up previous test results..."
        script.sh "rm -rf ${videosDir()}"
        script.sh "rm -rf ${screenshotsDir()}"
        script.sh "rm -rf integrationTests/cypress-reports"
    }

    String writePasswd() {
        def passwdPath = ".jenkins/etc/passwd"

        // e.g. "jenkins:x:1000:1000::/home/jenkins:/bin/sh"
        def etcPasswd = readJenkinsUserFromEtcPasswd()
        String passwd = readJenkinsUserFromEtcPasswdCutOffAfterGroupId(etcPasswd) + ":${script.pwd()}:/bin/sh"

        script.writeFile file: passwdPath, text: passwd
        return passwdPath
    }

    /**
     * Return from /etc/passwd (for user that executes build) only username, pw, UID and GID.
     * e.g. "jenkins:x:1000:1000:"
     */
    String readJenkinsUserFromEtcPasswdCutOffAfterGroupId(def etcPasswd) {
        def regexMatchesUntilFourthColon = "(.*?:){4}"

        // Storing matcher in a variable might lead to java.io.NotSerializableException: java.util.regex.Matcher
        if (!(etcPasswd =~ regexMatchesUntilFourthColon)) {
            script.error "/etc/passwd entry for current user does not match user:x:uid:gid:"
            return ""
        }
        return (etcPasswd =~ regexMatchesUntilFourthColon)[0][0]
    }

    String readJenkinsUserFromEtcPasswd() {
        // Query current jenkins user string, e.g. "jenkins:x:1000:1000:Jenkins,,,:/home/jenkins:/bin/bash"
        // An alternative (dirtier) approach: https://github.com/cloudogu/docker-golang/blob/master/Dockerfile
        def userName = script.sh(returnStdout: true, script: "whoami").trim()
        String jenkinsUserFromEtcPasswd = script.sh(returnStdout: true, script: "cat /etc/passwd | grep $userName").trim()

        if (jenkinsUserFromEtcPasswd.isEmpty()) {
            script.error "Unable to parse user jenkins from /etc/passwd."
        }
        return jenkinsUserFromEtcPasswd
    }
}
