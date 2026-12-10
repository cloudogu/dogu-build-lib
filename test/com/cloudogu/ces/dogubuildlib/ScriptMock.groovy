package com.cloudogu.ces.dogubuildlib

import groovy.json.JsonSlurper
import org.yaml.snakeyaml.Yaml

class ScriptMock {
    def env = [WORKSPACE: "", HOME: ""]

    boolean expectedIsPullRequest = false
    boolean unstable = false
    String unstableMsg = ""
    def expectedQGate
    def expectedPwd

    /** Used when no value in expectedShRetValueForScript matches **/
    def expectedDefaultShRetValue
    def expectedShRetValueForScript = [:]
    Map<String, Throwable> expectedShCommandToThrow = [:]

    String actualSonarQubeEnv

    Map actualTimeoutParams = [:]

    List<Map> actualUsernamePasswordArgs = []
    List<String> actualShStringArgs = new LinkedList<>()
    List<String> allActualArgs = new LinkedList<>()
    List<String> actualEcho = new LinkedList<>()
    float milliSecondsSleeped = 0

    LinkedHashMap<Object, Object> actualJUnitFlags = new LinkedHashMap<>()

    List<String> actualShMapArgs = new LinkedList<>()

    List<Map<String, String>> writeFileParams = new LinkedList<>()
    Map actualFileArgs
    Map actualStringArgs
    Map files = new HashMap<String, String>()
    List<String> existingFiles = new LinkedList<String>()
    List<List<String>> actualWithEnv = []

    Map<String, Object> jsonFiles = new HashMap<>()

    String actualDir
    List<String> actualDirs = []
    String currentDir
    def actualGitArgs

    Map<String, Object> yamlFiles = new HashMap<>()
    List<Map> actualCheckoutArgs = []
    Map<String, Throwable> checkoutUrlToThrow = [:]
    List<Map> actualCatchErrorArgs = []
    List<Throwable> caughtErrors = []

    ScriptMock() {
    }

    String sh(String args) {
        actualShStringArgs.add(args.toString())
        allActualArgs.add(args.toString())
        return getReturnValueFor(args)
    }

    void junit(LinkedHashMap<Object, Object> map = [:]) {
        actualJUnitFlags = map
    }

    String sh(Map<String, Object> args) {
        actualShMapArgs.add(args.script.toString())
        allActualArgs.add(args.script.toString())

        return getReturnValueFor(args.get('script'))
    }

    private Object getReturnValueFor(Object arg) {
        // toString() to make Map also match GStrings
        def error = expectedShCommandToThrow.get(arg.toString().trim())
        if (error != null) {
            throw error
        }

        def value = expectedShRetValueForScript.get(arg.toString().trim())
        if (value == null) {
            return expectedDefaultShRetValue
        }
        if (value instanceof List) {
            // If an exception is thrown here that means that less list items have been passed to
            // expectedShRetValueForScript.put('shell command', List) than actual calls to 'shell command'.
            // That is, you have to add more items!
            return ((List) value).removeAt(0)
        } else {
            return value
        }
    }

    boolean isPullRequest() {
        return expectedIsPullRequest
    }

    def timeout(Map params, closure) {
        actualTimeoutParams = params
        return closure.call()
    }

    def waitForQualityGate() {
        return expectedQGate
    }

    def unstable() {
        unstable = true
    }

    def unstable(String msg) {
        unstable = true
        unstableMsg = msg
    }

    List<Map> actualHttpRequestArgs = []
    Throwable httpRequestError

    def httpRequest(Map args) {
        if (httpRequestError != null) {
            throw httpRequestError
        }
        actualHttpRequestArgs.add(args)
        return [status: 200, content: "ok"]
    }

    void withSonarQubeEnv(String sonarQubeEnv, Closure closure) {
        actualSonarQubeEnv = sonarQubeEnv
        closure.call()
    }

    void withEnv(List<String> env, Closure closure) {
        actualWithEnv.add(env)
        closure.call()
    }

    static def withCredentials(Closure closure) {
        closure.call()
    }

    // Real Jenkins pipeline code (loginBackend(), pushPreRelease()) calls the
    // two-argument form withCredentials(bindings, closure). This mock ignores the
    // binding list's content (the test sets env.TOKEN_ID/TOKEN_SECRET directly) and
    // just runs the closure.
    static def withCredentials(List bindings, Closure closure) {
        closure.call()
    }

    void usernamePassword(Map args) {
        actualUsernamePasswordArgs.add(args)
    }

    void file(Map args) {
        actualFileArgs = args
    }

    void string(Map args) {
        actualStringArgs = args
    }

    static void error(String args) {
        throw new RuntimeException(args)
    }

    void echo(String msg) {
        actualEcho.add(msg)
    }

    String pwd() { expectedPwd }

    def git(def args) {
        actualGitArgs = args
        return args
    }

    void writeFile(Map<String, String> params) {
        writeFileParams.add(params)
    }

    String readFile(String file) {
        return files.get(file)
    }

    boolean fileExists(String file) {
        return existingFiles.contains(file) || (currentDir != null && existingFiles.contains("${currentDir}/${file}".toString()))
    }

    /** Matches existingFiles relative to the current dir() against a glob with "*" wildcards. */
    Object[] findFiles(Map args) {
        String prefix = currentDir != null ? "${currentDir}/" : ""
        String regex = java.util.regex.Pattern.quote(prefix + args.glob).replace("*", "\\E[^/]*\\Q")
        return existingFiles.findAll { it ==~ regex }.collect { [path: it] } as Object[]
    }

    Object readYaml(Map args) {
        if (args.text != null) {
            return new Yaml().load(args.text as String)
        }
        return yamlFiles.get(args.file)
    }

    void writeYaml(Map args) {
        if (yamlFiles.containsKey(args.file) && !args.overwrite) {
            throw new RuntimeException("${args.file} already exists")
        }
        yamlFiles.put(args.file as String, args.data)
    }

    void checkout(Map args) {
        actualCheckoutArgs.add(args)
        String url = args.userRemoteConfigs[0].url
        if (checkoutUrlToThrow.containsKey(url)) {
            throw checkoutUrlToThrow.get(url)
        }
    }

    /** Like Jenkins: swallows errors of the body, rethrows interruptions if catchInterruptions is false. */
    void catchError(Map args, Closure closure) {
        actualCatchErrorArgs.add(args)
        try {
            closure.call()
        } catch (InterruptedException e) {
            if (args.catchInterruptions == false) {
                throw e
            }
            caughtErrors.add(e)
        } catch (Exception e) {
            caughtErrors.add(e)
        }
    }

    String readFile(Map<String, String> args) {
        String path = args.get("file")
        if (path != null) {
            return files.get(path) ?: (currentDir != null ? files.get("${currentDir}/${path}".toString()) : null)
        }

        throw new InputMismatchException()
    }

    void sleep(seconds) {
        milliSecondsSleeped += seconds
    }

    void sleep(Map<String, Object> args) {
        if (args.get('unit') != 'SECONDS') {
            throw new InputMismatchException("ScriptMock.sleep(Map) only supports unit: 'SECONDS', got: ${args.get('unit')}")
        }
        milliSecondsSleeped += (args.get('time') as Number)
    }

    Object readJSON(Map<String, Object> args) {
        String text = args.get('text')
        if (text != null) {
            def slurper = new JsonSlurper()
            return slurper.parseText(text)
        }

        String path = args.get("file")
        if (path != null) {
            return jsonFiles.get(path)
        }

        throw new InputMismatchException()
    }

    void writeJSON(Map<String, Object> args) {
        String path = args.get("file")
        def json = args.get('json')
        if (json != null && path != null) {
            jsonFiles.put(path, json)
            return
        }

        throw new InputMismatchException()
    }

    void dir(String dir, Closure closure) {
        actualDir = dir
        actualDirs.add(dir)
        currentDir = dir
        try {
            closure.call()
        } finally {
            currentDir = null
        }
    }

    def getActualWithEnv() {
        actualWithEnv.isEmpty() ? null : actualWithEnv[actualWithEnv.size() - 1]
    }

    Map<String, String> actualWithEnvAsMap(int index = actualWithEnv.size() - 1) {
        if (index < 0) {
            return null
        }
        actualWithEnv[index].collectEntries { [it.split('=')[0], it.split('=')[1]] }
    }

    def archiveArtifacts(Map<String, Object> args) {
        actualEcho.add("archive artifacts: " + args.toString())
    }
}