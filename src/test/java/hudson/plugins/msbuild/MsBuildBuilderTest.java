package hudson.plugins.msbuild;

import hudson.EnvVars;
import hudson.Launcher;
import hudson.console.ConsoleNote;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.Computer;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.ParametersAction;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.PasswordParameterDefinition;
import hudson.model.Result;
import hudson.model.StringParameterDefinition;
import hudson.model.TextParameterDefinition;
import hudson.model.BuildVariableContributor;
import hudson.slaves.EnvironmentVariablesNodeProperty;
import hudson.tasks.Builder;
import hudson.util.ArgumentListBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.TestExtension;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.jvnet.hudson.test.recipes.LocalData;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

/**
 * @author Jonathan Zimmerman
 */
class MsBuildBuilderTest {

    // --- pure helpers -------------------------------------------------------

    @Test
    void shouldStripQuotedArguments() {
        String[] tokenizedArgs = MsBuildBuilder.tokenizeArgs("/p:Platform=\"Any CPU\"");
        assertArrayEquals(new String[] {"/p:Platform=Any CPU"}, tokenizedArgs);
    }

    @Test
    void shouldSplitArguments() {
        String[] tokenizedArgs = MsBuildBuilder.tokenizeArgs("/t:Build /p:Configuration=Debug");
        assertArrayEquals(new String[] {"/t:Build", "/p:Configuration=Debug"}, tokenizedArgs);
    }

    @Test
    void tokenizeArgsMarksQuotedTokens() {
        BitSet quoted = new BitSet();
        String[] tokens = MsBuildBuilder.tokenizeArgs("a \"b c\" d\"\"e \"\" f \\\"g\\\"", quoted);
        assertArrayEquals(new String[] {"a", "b c", "de", "", "f", "\"g\""}, tokens);
        // an escaped quote does not count
        assertEquals(BitSet.valueOf(new long[] {0b1110}), quoted);
    }

    @Test
    void splitWholeVariable() {
        EnvVars env = new EnvVars("A", "/p:X=1 /m", "P", "/p:V=1 -x /t:B", "ALIAS", "/p:Y=2 /v:m");
        Map<String, String> buildVariables = Map.of("V", "1 -x", "AXIS", "/p:Y=2 /v:m");
        Set<String> none = Set.of();
        assertArrayEquals(new String[] {"/p:X=1", "/m"},
                MsBuildBuilder.splitWholeVariable("${A}", env, buildVariables, none, false));
        assertArrayEquals(new String[] {"/p:X=1", "/m"},
                MsBuildBuilder.splitWholeVariable("$a", env, buildVariables, none, false));
        assertArrayEquals(new String[] {"/p:X=1", "/m"},
                MsBuildBuilder.splitWholeVariable("%a%", env, buildVariables, none, true));
        // ${} and $NAME were never expanded in default args, build variables never by cmd.exe
        assertNull(MsBuildBuilder.splitWholeVariable("${A}", env, buildVariables, none, true));
        assertArrayEquals(new String[] {"/p:Y=2", "/v:m"},
                MsBuildBuilder.splitWholeVariable("${AXIS}", env, buildVariables, none, false));
        assertNull(MsBuildBuilder.splitWholeVariable("%AXIS%", env, buildVariables, none, false));
        // the value of build variable V with a space inside P could add a switch of its own
        assertNull(MsBuildBuilder.splitWholeVariable("${P}", env, buildVariables, none, false));
        assertArrayEquals(new String[] {"/p:Y=2", "/v:m"},
                MsBuildBuilder.splitWholeVariable("${ALIAS}", env, buildVariables, none, false));
        assertNull(MsBuildBuilder.splitWholeVariable("${A}", env, buildVariables, Set.of("a"), false));
        assertNull(MsBuildBuilder.splitWholeVariable("${NOPE}", env, buildVariables, none, false));
        assertNull(MsBuildBuilder.splitWholeVariable("/p:Z=${A}", env, buildVariables, none, false));
        assertNull(MsBuildBuilder.splitWholeVariable("$A.B", env, buildVariables, none, false));
        assertNull(MsBuildBuilder.splitWholeVariable("%A:B%", new EnvVars("A:B", "/p:X=1 /m"), buildVariables,
                none, true));
    }

    @Test
    void splitWholeVariableGuardsParameterValues() {
        Set<String> none = Set.of();
        // Jenkins put the parameter values into the environment variable before the builder sees it
        EnvVars env = new EnvVars("BS", "/p:A=\"\\\" /p:B=\"nightly -logger:X,\\\\h\\e.dll\"",
                "Q", "\"/p:X=a\" -logger:y\"", "PLATFORM_ARGS", "/p:Platform=\"Any CPU\" /m",
                "TAB", "/p:A=\"x\ty\" /m", "MB", "/p:V=${AXIS} /t:Build", "N", "X", "X", "/a /b");
        // a backslash before a configured quote would turn it into a literal one
        assertNull(MsBuildBuilder.splitWholeVariable("${BS}", env,
                Map.of("V", "\\", "W", "-logger:X,\\\\h\\e.dll"), none, false));
        assertNull(MsBuildBuilder.splitWholeVariable("${Q}", env, Map.of("V", "a\""), none, false));
        // a second parameter with a copy of the whole value does not vouch for the first one inside it
        EnvVars held = new EnvVars("ARGS", "/p:V=1 -t:Evil /t:B", "FORWARD", "/p:A=1 /m", "OWN", "/p:A=x y /m");
        assertNull(MsBuildBuilder.splitWholeVariable("${ARGS}", held,
                Map.of("V", "1 -t:Evil", "W", "/p:V=1 -t:Evil /t:B"), none, false));
        // all of another parameter, and the parameter itself next to an unrelated one, still split
        assertArrayEquals(new String[] {"/p:A=1", "/m"}, MsBuildBuilder.splitWholeVariable("${FORWARD}", held,
                Map.of("BUILD_ARGS", "/p:A=1 /m", "PLATFORM", "x64"), none, false));
        assertArrayEquals(new String[] {"/p:A=x", "y", "/m"}, MsBuildBuilder.splitWholeVariable("${own}", held,
                Map.of("OWN", "/p:A=x y /m", "OTHER", "x y"), none, false));
        // a value that does not move where the arguments start or end is no reason to keep it one
        assertArrayEquals(new String[] {"/p:Platform=Any CPU", "/m"},
                MsBuildBuilder.splitWholeVariable("${PLATFORM_ARGS}", env, Map.of("PLATFORM", "Any CPU"), none,
                        false));
        assertArrayEquals(new String[] {"/p:A=x\ty", "/m"},
                MsBuildBuilder.splitWholeVariable("${TAB}", env, Map.of(), none, false));
        // a build variable inside an environment variable, like a matrix axis, as 1.44 expanded it
        assertArrayEquals(new String[] {"/p:V=1.0", "/t:Build"},
                MsBuildBuilder.splitWholeVariable("${MB}", env, Map.of("AXIS", "1.0"), none, false));
        // the environment wins over a build variable of the same name
        assertArrayEquals(new String[] {"/a", "/b"},
                MsBuildBuilder.splitWholeVariable("${X}", env, Map.of("X", "/c"), none, false));
        // %${N}% is %X% when ${N} is X, but default args never expand ${N}
        assertArrayEquals(new String[] {"/a", "/b"},
                MsBuildBuilder.splitWholeVariable("%${N}%", env, Map.of(), none, false));
        assertNull(MsBuildBuilder.splitWholeVariable("%${N}%", env, Map.of(), none, true));
        // a value with the character the placeholders are made of, or with thousands of build variables in it,
        // is not compared and stays one argument
        assertNull(MsBuildBuilder.splitWholeVariable("${P}", new EnvVars("P", "/p:A=x\u0001 /m"), Map.of("V", "x"),
                none, false));
        Map<String, String> many = new HashMap<>();
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < 6001; i++) {
            many.put("N" + i, "v" + i + ";");
            all.append("v").append(i).append("; ");
        }
        assertNull(MsBuildBuilder.splitWholeVariable("${ALL}", new EnvVars("ALL", all.toString()), many, none, false));
        // a BuildVariableContributor may hand out a null name or value
        Map<String, String> odd = new HashMap<>();
        odd.put(null, "x");
        odd.put("NULL", null);
        assertArrayEquals(new String[] {"/a", "/b"}, MsBuildBuilder.splitWholeVariable("${X}", env, odd, none, false));
    }

    @Test
    void expandArgumentKeepsVariableValuesFromAddingProperties() {
        Map<String, String> variables = Map.of("${V}", "1;Injected=yes", "${C}", "A,B", "${OK}", "1.0",
                "${PROPS}", "A=1;B=2", "${Q}", "1;Injected=\"yes\"", "${IN}", "a\";Injected=yes;b=\"", "${SP}", "a b", "%V:1=2%", "2;Injected=yes",
                "${OPEN}", "a\"");
        UnaryOperator<String> expand = text -> {
            for (Map.Entry<String, String> variable : variables.entrySet()) {
                text = text.replace(variable.getKey(), variable.getValue());
            }
            return text;
        };
        // msbuild.exe splits a property switch at ; and , outside quotes
        assertEquals("/p:V=\"1;Injected=yes\"", MsBuildBuilder.expandArgument("/p:V=${V}", expand));
        assertEquals("-property:D=\"A,B\";E=1.0", MsBuildBuilder.expandArgument("-property:D=${C};E=${OK}", expand));
        assertEquals("/P:X=\"2;Injected=yes\"", MsBuildBuilder.expandArgument("/P:X=%V:1=2%", expand));
        assertEquals("--restoreProperty:V=\"1;Injected=yes\"",
                MsBuildBuilder.expandArgument("--restoreProperty:V=${V}", expand));
        // an argument with quotes passes as written, so a value with a space needs quotes of its own
        assertEquals("/p:T=\"a b\";V=\"1;Injected=yes\";L=\"x y\"",
                MsBuildBuilder.expandArgument("/p:T=${SP};V=${V};L=x y", expand));
        // nothing to protect: no separator from a variable
        assertEquals("/p:T=a b;V=1.0", MsBuildBuilder.expandArgument("/p:T=${SP};V=${OK}", expand));
        assertEquals("/p:T=1.0,V=\"A,B\"", MsBuildBuilder.expandArgument("/p:T=${OK},V=${C}", expand));
        assertEquals("/p:D=\"1.0;x\"", MsBuildBuilder.expandArgument("/p:D=\"${OK};x\"", expand));
        // a variable that is a whole property is meant to hold several
        assertEquals("/p:A=1;B=2;C=3", MsBuildBuilder.expandArgument("/p:${PROPS};C=3", expand));
        // other switches are not lists of name=value
        assertEquals("/t:1;Injected=yes", MsBuildBuilder.expandArgument("/t:${V}", expand));
        // msbuild.exe drops quotes around the whole argument, so they do not keep the value together
        assertEquals("/p:V=\"1;Injected=yes\"", MsBuildBuilder.expandArgument("\"/p:V=${V}\"", expand));
        assertEquals("/p:T=a b", MsBuildBuilder.expandArgument("\"/p:T=${SP}\"", expand));
        assertEquals("\"/t:${V}\"".replace("${V}", "1;Injected=yes"),
                MsBuildBuilder.expandArgument("\"/t:${V}\"", expand));
        assertEquals("x\"y:1.0", MsBuildBuilder.expandArgument("x\"y:${OK}", expand));
        // other quotes in the name of the switch cannot be told apart
        assertNull(MsBuildBuilder.expandArgument("/\"p\":V=${V}", expand));
        assertNull(MsBuildBuilder.expandArgument("\"/p:V=\"${V}", expand));
        assertNull(MsBuildBuilder.expandArgument("\"/p:A=\"x\";V=${V}\"", expand));
        // a quote of its own could close the quotes again
        assertNull(MsBuildBuilder.expandArgument("/p:V=${Q}", expand));
        assertNull(MsBuildBuilder.expandArgument("/p:D=\"x;${IN}\"", expand));
        // its own quotes around its own separators keep it one value
        assertEquals("/p:V=a\";Injected=yes;b=\"", MsBuildBuilder.expandArgument("/p:V=${IN}", expand));
        assertNull(MsBuildBuilder.expandArgument("/p:V=${OPEN};W=1", expand));
    }

    @Test
    void escapedQuotesKeepTextTogether() {
        assertArrayEquals(new String[] {"/p:T=\"a b\"", "/m"}, MsBuildBuilder.tokenizeArgs("/p:T=\\\"a b\\\" /m"));
        assertArrayEquals(new String[] {"/p:D=\"A=1;B=two words\""},
                MsBuildBuilder.tokenizeArgs("/p:D=\\\"A=1;B=two words\\\""));
        assertArrayEquals(new String[] {"/p:T=\"a\"", "b"}, MsBuildBuilder.tokenizeArgs("/p:T=\\\"a\\\" b"));
        assertArrayEquals(new String[] {"/p:T=a \"b c\" d", "/m"},
                MsBuildBuilder.tokenizeArgs("\"/p:T=a \\\"b c\\\" d\" /m"));
        // one without its pair takes the rest, which then cannot be passed
        assertArrayEquals(new String[] {"/p:T=a\"b /m"}, MsBuildBuilder.tokenizeArgs("/p:T=a\\\"b /m"));
    }

    @Test
    void misreadArgument() {
        // as msbuild.exe reads its command line: every argument comes back as it was given
        assertEquals(-1, MsBuildBuilder.misreadArgument(new ArgumentListBuilder("msbuild.exe", "/m", "/p:T=a b",
                "/p:D=\"A;B\"", "/p:T=\"a b\"", "/p:T=say \"hi\"", "/p:T=\"100%\"", "/p:O=C:\\my out\\",
                "/p:V=1\u00A0x", "/p:B=%PATH% 100%", "t.proj")));
        // "" inside the quotes cmd.exe needs ends them: the rest would be a switch of its own
        assertEquals(2, MsBuildBuilder.misreadArgument(
                new ArgumentListBuilder("msbuild.exe", "/m", "/p:V=a\" -t:Evil", "t.proj")));
        assertEquals(1, MsBuildBuilder.misreadArgument(new ArgumentListBuilder("msbuild.exe", "/p:V=a\"b", "t.proj")));
        assertEquals(1, MsBuildBuilder.misreadArgument(new ArgumentListBuilder("msbuild.exe", "\"x.sln")));
        assertEquals(1, MsBuildBuilder.misreadArgument(new ArgumentListBuilder("msbuild.exe", "/p:X=\\\"q\\\"")));
        // msbuild.exe splits the parameters of a switch at ; and , by rules of their own
        assertEquals(1, MsBuildBuilder.misreadArgument(
                new ArgumentListBuilder("msbuild.exe", "/p:V=a b\";Injected=yes;\"", "t.proj")));
        assertEquals(1, MsBuildBuilder.misreadArgument(
                new ArgumentListBuilder("msbuild.exe", "/t:a b\",Evil,\"", "t.proj")));
        // an empty argument leaves no piece
        assertEquals(2, MsBuildBuilder.misreadArgument(new ArgumentListBuilder("msbuild.exe", "/m", "")));
    }

    @Test
    void splitsAndUnquotesLikeMsBuild() {
        assertEquals(List.of("a", "\"b c\"", "d"), MsBuildBuilder.splitUnquoted("a  \"b c\"\td"));
        // "" inside quotes is a literal quote that ends them, \" a literal quote
        assertEquals(List.of("\"a\"\"", "b\""), MsBuildBuilder.splitUnquoted("\"a\"\" b\""));
        assertEquals(List.of("\"a\\\" b\""), MsBuildBuilder.splitUnquoted("\"a\\\" b\""));
        assertEquals("a\" b\\", MsBuildBuilder.unquote("\"a\"\" b\\\\\""));
        assertEquals("a\"b\\", MsBuildBuilder.unquote("a\\\"b\\"));
        for (char c : new char[] {' ', '\t', '\n', '\r', '\u000B', '\u0085', '\u00A0', '\u2007', '\u2028', '\u2029',
                '\u3000'}) {
            assertTrue(MsBuildBuilder.isDotNetWhiteSpace(c), Integer.toHexString(c));
        }
        for (char c : new char[] {'\b', '\u000E', 'a', '"', '\u200B', '\uFEFF'}) {
            assertFalse(MsBuildBuilder.isDotNetWhiteSpace(c), Integer.toHexString(c));
        }
    }

    @Test
    void secretValues() {
        // credentials are sensitive without being build variables; an empty or unknown secret has no value to find
        EnvVars env = new EnvVars("TOKEN", "t0ken", "MULTI", "a\r\nb");
        Map<String, String> buildVariables = new HashMap<>(Map.of("PW", "s3cret", "EMPTY", "", "MULTI", "a\r\nb"));
        buildVariables.put("NULL", null);
        assertEquals(Set.of("s3cret", "t0ken", "a\r\nb", "a b"), MsBuildBuilder.secretValues(
                Set.of("PW", "TOKEN", "EMPTY", "NULL", "MULTI", "UNKNOWN"), env, buildVariables));
    }

    @Test
    void passesAsWritten() {
        assertTrue(MsBuildBuilder.passesAsWritten("/p:DefineConstants=\"A;B\""));
        assertTrue(MsBuildBuilder.passesAsWritten("/p:A=\"x y\""));
        assertTrue(MsBuildBuilder.passesAsWritten("/p:A=\"\""));
        // msbuild.exe takes \" as a literal quote and "" inside quotes as a quote that ends them
        assertFalse(MsBuildBuilder.passesAsWritten("/p:X=\\\"q\\\""));
        assertFalse(MsBuildBuilder.passesAsWritten("\"x\"\"y\""));
        assertFalse(MsBuildBuilder.passesAsWritten("a\"b"));
        assertFalse(MsBuildBuilder.passesAsWritten("/p:A=\"1\"\u00A0x"));
        assertFalse(MsBuildBuilder.passesAsWritten("/p:A=\"100%\""));
        assertFalse(MsBuildBuilder.passesAsWritten("/p:A=x"));
        // a long run of quote pairs once overflowed the stack of a regular expression
        String pairs = "/p:A=" + "\"x\";".repeat(20_000);
        assertTrue(MsBuildBuilder.passesAsWritten(pairs));
        assertEquals(pairs, MsBuildBuilder.toWindowsCommand(new ArgumentListBuilder("msbuild.exe", pairs), 0)
                .toList().get(3));
    }

    @Test
    void endEscapedCharacter() {
        final String oneArgumentsWithEndBackslash = "\\\\RemoteServerName\\OfficialBuilds\\Published\\";
        String[] tokenizedArgs = MsBuildBuilder.tokenizeArgs(oneArgumentsWithEndBackslash);
        assertArrayEquals(new String[] {oneArgumentsWithEndBackslash}, tokenizedArgs);
    }

    @Test
    void backslashesAreLiteral() {
        assertArrayEquals(new String[] {"/p:OutDir=bin\\", "/m"}, MsBuildBuilder.tokenizeArgs("/p:OutDir=bin\\ /m"));
        assertArrayEquals(new String[] {"/p:Pub=\\\\srv\\share", "/p:A=x\\\\y"},
                MsBuildBuilder.tokenizeArgs("/p:Pub=\\\\srv\\share /p:A=x\\\\y"));
    }

    @Test
    void backslashesBeforeQuoteFollowWindowsRules() {
        assertArrayEquals(new String[] {"/p:DefineConstants=\"A;B\"", "/m"},
                MsBuildBuilder.tokenizeArgs("/p:DefineConstants=\\\"A;B\\\" /m"));
        assertArrayEquals(new String[] {"/p:X=a \"q\" b"}, MsBuildBuilder.tokenizeArgs("/p:X=\"a \\\"q\\\" b\""));
        assertArrayEquals(new String[] {"/p:Out=C:\\a b\\", "/m"},
                MsBuildBuilder.tokenizeArgs("\"/p:Out=C:\\a b\\\\\" /m"));
        assertArrayEquals(new String[] {"a\\\"b c"}, MsBuildBuilder.tokenizeArgs("a\\\\\\\"b\" c\""));
        assertArrayEquals(new String[] {"\\\\"}, MsBuildBuilder.tokenizeArgs("\\\\"));
    }

    @Test
    void onlyDoubleQuotesGroup() {
        assertArrayEquals(new String[] {"/p:A='x", "y'", "", "a b"},
                MsBuildBuilder.tokenizeArgs("  /p:A='x\ty'  \"\"  \"a b\" "));
    }

    @Test
    void tokenizeNullGivesEmptyArray() {
        assertEquals(0, MsBuildBuilder.tokenizeArgs(null).length);
    }

    @Test
    void testValidCharset() {
        assertEquals(65001, MsBuildBuilder.getCodePageIdentifier(StandardCharsets.UTF_8));
    }

    @Test
    void testInvalidCharset() {
        assertEquals(0, MsBuildBuilder.getCodePageIdentifier(Charset.forName("ISO-8859-16")),
                "Code page for unrecognized charset should be 0");
    }

    @Test
    void utf16HasNoChcpCodePage() {
        // chcp rejects 1200/12000/12001, and lines cannot be split on '\n' bytes
        assertEquals(0, MsBuildBuilder.getCodePageIdentifier(StandardCharsets.UTF_16));
        assertEquals(0, MsBuildBuilder.getCodePageIdentifier(Charset.forName("UTF-32")));
    }

    @Test
    void testNullCharset() {
        assertThrows(NullPointerException.class, () -> MsBuildBuilder.getCodePageIdentifier(null));
    }

    @Test
    void testCaseInsensitivity() {
        // Charset.name() is lower/mixed case for these, the map keys are upper case
        assertEquals("windows-1252", Charset.forName("windows-1252").name());
        assertEquals(1252, MsBuildBuilder.getCodePageIdentifier(Charset.forName("windows-1252")));
        assertEquals(932, MsBuildBuilder.getCodePageIdentifier(Charset.forName("Shift_JIS")));
    }

    @Test
    void deprecatedConstructorDefaultsChcpToEnabled() {
        @SuppressWarnings("deprecation")
        MsBuildBuilder builder = new MsBuildBuilder("vs", "a.sln", "/m", true, true, true);
        assertFalse(builder.getDoNotUseChcpCommand());
        assertEquals("vs", builder.getMsBuildName());
        assertEquals("a.sln", builder.getMsBuildFile());
        assertEquals("/m", builder.getCmdLineArgs());
        assertTrue(builder.getBuildVariablesAsProperties());
        assertTrue(builder.getContinueOnBuildFailure());
        assertTrue(builder.getUnstableIfWarnings());
    }

    @Test
    void toolFullPathAppendsExeForDirectory(@TempDir Path dir) throws Exception {
        Launcher launcher = new Launcher.LocalLauncher(null);
        assertEquals(dir + "\\msbuild.exe", MsBuildBuilder.getToolFullPath(launcher, dir.toString(), "msbuild.exe"));
    }

    @Test
    void toolFullPathKeepsTrailingBackslashOfDirectory(@TempDir Path dir) throws Exception {
        String vs = Files.createDirectory(dir.resolve("vs")) + "\\";
        assertEquals(vs + "msbuild.exe",
                MsBuildBuilder.getToolFullPath(new Launcher.LocalLauncher(null), vs, "msbuild.exe"));
    }

    @Test
    void toolFullPathKeepsFile(@TempDir Path dir) throws Exception {
        Path exe = Files.createFile(dir.resolve("msbuild.exe"));
        Launcher launcher = new Launcher.LocalLauncher(null);
        assertEquals(exe.toString(), MsBuildBuilder.getToolFullPath(launcher, exe.toString(), "msbuild.exe"));
    }

    @Test
    void toolFullPathOfNullIsTreatedAsCurrentDirectory() throws Exception {
        // "" resolves to the working directory, which is a directory, so the exe name is appended
        assertEquals("\\msbuild.exe",
                MsBuildBuilder.getToolFullPath(new Launcher.LocalLauncher(null), null, "msbuild.exe"));
    }

    // --- configuration ------------------------------------------------------

    @Test
    @WithJenkins
    void configRoundtrip(JenkinsRule r) throws Exception {
        MsBuildInstallation vs = new MsBuildInstallation("VS2022", "C:\\MSBuild", Collections.emptyList(), "/m");
        descriptor(r).setInstallations(vs);
        FreeStyleProject project = r.createFreeStyleProject();
        MsBuildBuilder before = new MsBuildBuilder("VS2022", "src\\app.sln", "/t:Rebuild /p:Configuration=Release",
                true, true, true, true);
        project.getBuildersList().add(before);

        r.configRoundtrip(project);

        MsBuildBuilder after = project.getBuildersList().get(MsBuildBuilder.class);
        assertNotSame(before, after);
        r.assertEqualDataBoundBeans(before, after);
        assertEquals(vs.getName(), after.getMsBuild().getName());
    }

    @Test
    @WithJenkins
    @LocalData
    void legacyConfigLoads(JenkinsRule r) throws Exception {
        // job saved by plugin 1.26, before doNotUseChcpCommand existed
        FreeStyleProject project = r.jenkins.getItemByFullName("MsBuildBuilder-1-26", FreeStyleProject.class);
        MsBuildBuilder builder = project.getBuildersList().get(MsBuildBuilder.class);
        assertEquals("(Default)", builder.getMsBuildName());
        assertEquals("project.proj", builder.getMsBuildFile());
        assertEquals("/verbosity:detailed", builder.getCmdLineArgs());
        assertFalse(builder.getBuildVariablesAsProperties());
        assertFalse(builder.getContinueOnBuildFailure());
        assertFalse(builder.getUnstableIfWarnings());
        assertFalse(builder.getDoNotUseChcpCommand());
        assertNull(builder.getMsBuild(), "no installation named (Default) is configured");

        r.configRoundtrip(project);
        r.assertEqualDataBoundBeans(builder, project.getBuildersList().get(MsBuildBuilder.class));
    }

    @Test
    @WithJenkins
    void descriptorBasics(JenkinsRule r) {
        MsBuildBuilder.DescriptorImpl d = descriptor(r);
        assertEquals("Build a Visual Studio project or solution using MSBuild", d.getDisplayName());
        assertTrue(d.isApplicable(FreeStyleProject.class));
        assertSame(r.jenkins.getDescriptorByType(MsBuildInstallation.DescriptorImpl.class), d.getToolDescriptor());

        MsBuildInstallation vs = new MsBuildInstallation("VS", "C:\\MSBuild", Collections.emptyList(), null);
        d.setInstallations(vs);
        MsBuildInstallation[] copy = d.getInstallations();
        copy[0] = null;
        assertSame(vs, d.getInstallations()[0], "getInstallations must return a defensive copy");
    }

    // --- perform ------------------------------------------------------------

    @Test
    @WithJenkins
    void defaultCommandLine(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, "app.sln", "/t:Build", false, false, false, false));

        r.assertBuildStatusSuccess(run.build);
        assertEquals(windows("\"chcp", "65001", "&", "msbuild.exe", "/t:Build", "app.sln",
                "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
        r.assertLogContains("Path To MSBuild.exe: msbuild.exe", run.build);
    }

    @Test
    @WithJenkins
    void doNotUseChcpCommand(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, "", "", false, false, false, true));

        assertEquals(windows("\"msbuild.exe", "&&", "exit", "%%ERRORLEVEL%%\""),
                run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void unknownCharsetSkipsChcp(JenkinsRule r) throws Exception {
        MsBuildBuilder builder = new MsBuildBuilder(null, null, "", false, false, false, false);
        Run run = run(r, builder, null, Charset.forName("ISO-8859-16"));

        assertFalse(String.join(" ", run.launcher.lastCommand()).contains("chcp"));
    }

    @Test
    @WithJenkins
    void usesConfiguredInstallation(JenkinsRule r, @TempDir Path dir) throws Exception {
        Path exe = Files.createFile(dir.resolve("MSBuild.exe"));
        descriptor(r).setInstallations(
                new MsBuildInstallation("VS", exe.toString(), Collections.emptyList(), "/nologo /m"));

        Run run = run(r, new MsBuildBuilder("VS", null, "", false, false, false, true));

        r.assertBuildStatusSuccess(run.build);
        assertEquals(windows("\"" + exe, "/nologo", "/m", "&&", "exit", "%%ERRORLEVEL%%\""),
                run.launcher.lastCommand());
        r.assertLogContains("Path To MSBuild.exe: " + exe, run.build);
    }

    @Test
    @WithJenkins
    void installationWithoutDefaultArgs(JenkinsRule r, @TempDir Path dir) throws Exception {
        Path exe = Files.createFile(dir.resolve("MSBuild.exe"));
        descriptor(r).setInstallations(new MsBuildInstallation("VS", exe.toString(), Collections.emptyList(), null));

        Run run = run(r, new MsBuildBuilder("VS", null, "", false, false, false, true));

        assertEquals(windows("\"" + exe, "&&", "exit", "%%ERRORLEVEL%%\""),
                run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void noInstallationNameIgnoresConfiguredOnes(JenkinsRule r, @TempDir Path dir) throws Exception {
        Path exe = Files.createFile(dir.resolve("MSBuild.exe"));
        descriptor(r).setInstallations(new MsBuildInstallation("VS", exe.toString(), Collections.emptyList(), null));

        Run run = run(r, new MsBuildBuilder(null, null, "", false, false, false, true));

        assertEquals(windows("\"msbuild.exe", "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
        r.assertLogNotContains("is not configured", run.build);

        // the entry of the build step for no installation
        run = run(r, new MsBuildBuilder("(Default)", null, "", false, false, false, true));
        assertEquals(windows("\"msbuild.exe", "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
        r.assertLogNotContains("is not configured", run.build);

        // a removed installation falls back to the PATH, which may hold another version
        run = run(r, new MsBuildBuilder("VS2019", null, "", false, false, false, true));
        assertEquals(windows("\"msbuild.exe", "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
        r.assertLogContains("MSBuild installation 'VS2019' is not configured, using msbuild.exe from the PATH",
                run.build);
    }

    @Test
    @WithJenkins
    void failsWhenNodeIsGone(JenkinsRule r, @TempDir Path dir) throws Exception {
        Path exe = Files.createFile(dir.resolve("MSBuild.exe"));
        descriptor(r).setInstallations(new MsBuildInstallation("VS", exe.toString(), Collections.emptyList(), null));
        MsBuildBuilder builder = new MsBuildBuilder("VS", null, "", false, false, false, true);
        FreeStyleProject p = r.createFreeStyleProject();
        RecordingLauncher[] launcher = new RecordingLauncher[1];
        p.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher l, BuildListener listener)
                    throws InterruptedException, IOException {
                launcher[0] = new RecordingLauncher(listener);
                // static mocks are per thread, so this has to happen on the executor
                Computer gone = org.mockito.Mockito.spy(Computer.currentComputer());
                org.mockito.Mockito.doReturn(null).when(gone).getNode();
                try (var computer = org.mockito.Mockito.mockStatic(Computer.class)) {
                    computer.when(Computer::currentComputer).thenReturn(gone);
                    return builder.perform(build, launcher[0], listener);
                }
            }
        });

        FreeStyleBuild build = r.assertBuildStatus(Result.FAILURE, p.scheduleBuild2(0));

        r.assertLogContains("The node of this build is no longer available", build);
        assertTrue(launcher[0].commands.isEmpty());
    }

    @Test
    @WithJenkins
    void selectsInstallationByName(JenkinsRule r, @TempDir Path dir) throws Exception {
        Path first = Files.createFile(dir.resolve("first.exe"));
        Path second = Files.createFile(dir.resolve("second.exe"));
        descriptor(r).setInstallations(
                new MsBuildInstallation("A", first.toString(), Collections.emptyList(), null),
                new MsBuildInstallation("B", second.toString(), Collections.emptyList(), null));

        Run run = run(r, new MsBuildBuilder("B", null, "", false, false, false, true));

        assertTrue(line(run).startsWith("\"" + second + " "), line(run));
    }

    @Test
    @WithJenkins
    void missingExecutableFailsBuild(JenkinsRule r, @TempDir Path dir) throws Exception {
        descriptor(r).setInstallations(new MsBuildInstallation("VS", dir.toString(), Collections.emptyList(), null));

        Run run = run(r, new MsBuildBuilder("VS", null, "", false, false, false, false));

        r.assertBuildStatus(Result.FAILURE, run.build);
        r.assertLogContains(dir + "\\msbuild.exe doesn't exist", run.build);
        assertTrue(run.launcher.commands.isEmpty());
    }

    @Test
    @WithJenkins
    void expandsVariablesAndNormalizesWhitespace(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject("job");
        p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("CONFIG", "Release")));
        // JOB_NAME is only an environment variable, CONFIG also a build variable
        Run run = run(r, p, new MsBuildBuilder(null, "${JOB_NAME}\\${CONFIG}\t.sln",
                "/p:Configuration=${CONFIG}\t\r\n/p:Out=${JOB_NAME} \"/p:Title=a\tb\"", false, false, false, true), null);

        assertEquals(windows("\"msbuild.exe", "/p:Configuration=Release", "/p:Out=job",
                "\"/p:Title=a b\"", "\"job\\Release .sln\"", "&&", "exit", "%%ERRORLEVEL%%\""),
                run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void expandsWindowsVariables(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject("job");
        p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("B", "%PATH%")));
        // cmd.exe does not expand the quoted %, so the plugin has to; values and unknown names stay as they are
        Run run = run(r, p, new MsBuildBuilder(null, "%JOB_BASE_NAME%.sln", "/p:B=%b% /p:U=%NO_SUCH_VAR%",
                false, false, false, true), null);

        assertEquals(windows("\"msbuild.exe", "\"/p:B=%\"P\"ATH%\"", "\"/p:U=%\"N\"O_SUCH_VAR%\"", "job.sln",
                "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void expandsWindowsVariablesAsUsersWroteThem(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject("job");
        p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("ROOT", "C:\\Program Files\\src"),
                new StringParameterDefinition("SvnBranchName", "trunk"),
                new StringParameterDefinition("SITE", "Default Web Site"),
                new StringParameterDefinition("DEST", "C:\\deploy")));
        // from job configs attached to JENKINS-15029, JENKINS-11069 and JENKINS-7497, including the stray quote
        Run run = run(r, p, new MsBuildBuilder(null, "\"%root%\\%SvnBranchName%\\wbuilder_%JOB_NAME%_%SvnBranchName%.sln\"",
                "/t:Clean,Build /property:PublishProfile=Release;DeployIisAppPath=\"%SITE%/services/soap\";"
                        + "PublishDestination=%DEST%\";VisualStudioVersion=11.0",
                false, false, false, true), null);

        assertEquals(windows("\"msbuild.exe", "\"/t:Clean,Build\"",
                "\"/property:PublishProfile=Release;DeployIisAppPath=Default Web Site/services/soap;"
                        + "PublishDestination=C:\\deploy;VisualStudioVersion=11.0\"",
                "\"C:\\Program Files\\src\\trunk\\wbuilder_job_trunk.sln\"", "&&", "exit", "%%ERRORLEVEL%%\""),
                run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void windowsSecretIsMaskedInLog(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new PasswordParameterDefinition("SECRET", "hunter2", null)));
        Run run = run(r, p, new MsBuildBuilder(null, null, "/p:Token=%secret% /m", false, false, false, true), null);

        assertTrue(line(run).contains(" /p:Token=hunter2 "), "msbuild still gets the value");
        r.assertLogNotContains("hunter2", run.build);
    }

    @Test
    @WithJenkins
    void defaultArgsKeepSecretsAndLineBreaksOutOfTheCommand(JenkinsRule r, @TempDir Path dir) throws Exception {
        Path exe = Files.createFile(dir.resolve("MSBuild.exe"));
        descriptor(r).setInstallations(new MsBuildInstallation("VS", exe.toString(), Collections.emptyList(),
                "/p:Token=%SECRET% /p:Note=%NOTE%"));
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new PasswordParameterDefinition("SECRET", "hunter2", null),
                new TextParameterDefinition("NOTE", "a\nwhoami", null)));

        Run run = run(r, p, new MsBuildBuilder("VS", null, "", false, false, false, true), null);

        assertTrue(line(run).contains(" /p:Token=hunter2 \"/p:Note=a whoami\" "), line(run));
        r.assertLogNotContains("hunter2", run.build);
    }

    @Test
    @WithJenkins
    void expandsWindowsVariablesInDefaultArgs(JenkinsRule r, @TempDir Path dir) throws Exception {
        Path exe = Files.createFile(dir.resolve("MSBuild.exe"));
        descriptor(r).setInstallations(new MsBuildInstallation("VS", exe.toString(), Collections.emptyList(),
                "/p:Name=%JOB_BASE_NAME% %JOB_BASE_NAME:~99% /p:Raw=${JOB_BASE_NAME}"));

        Run run = run(r, new MsBuildBuilder("VS", null, "", false, false, false, true));

        r.assertBuildStatusSuccess(run.build);
        assertTrue(line(run).contains(" /p:Name=" + run.build.getParent().getName() + " /p:Raw=${JOB_BASE_NAME} "),
                line(run));
    }

    @Test
    @WithJenkins
    void buildVariablesAsPropertiesExcludesSecrets(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new StringParameterDefinition("A", "1"),
                new PasswordParameterDefinition("SECRET", "hunter2", null)));
        Run run = run(r, p, new MsBuildBuilder(null, null, "", true, false, false, true), null);

        assertTrue(line(run).contains(" /p:A=1 "), line(run));
        assertFalse(line(run).contains("hunter2"), line(run));
    }

    @Test
    void trailingBackslashesBeforeClosingQuoteAreDoubled() {
        assertEquals("\"/p:OutDir=C:\\a b\\\\\"", MsBuildBuilder.doubleBackslashesBeforeClosingQuote("\"/p:OutDir=C:\\a b\\\""));
        assertEquals("\"a b\\\\\\\\\"", MsBuildBuilder.doubleBackslashesBeforeClosingQuote("\"a b\\\\\""));
        assertEquals("\"a b\"", MsBuildBuilder.doubleBackslashesBeforeClosingQuote("\"a b\""));
        assertEquals("C:\\out\\", MsBuildBuilder.doubleBackslashesBeforeClosingQuote("C:\\out\\"));
        assertEquals("\\\\\\\\\"", MsBuildBuilder.doubleBackslashesBeforeClosingQuote("\\\\\""), "only backslashes");
    }

    @Test
    @WithJenkins
    void outDirWithTrailingBackslash(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, "x.sln",
                "/p:Configuration=Release;OutDir=C:\\out\\ \"/p:Docs=C:\\a b\\\\\" /p:Plain=bin\\", false, false, false, true));

        // msbuild.exe reads \\" as \ followed by the closing quote
        assertEquals(windows("\"msbuild.exe", "\"/p:Configuration=Release;OutDir=C:\\out\\\\\"",
                "\"/p:Docs=C:\\a b\\\\\"", "/p:Plain=bin\\", "x.sln", "&&", "exit", "%%ERRORLEVEL%%\""),
                run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void escapedQuotesReachMsBuild(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, null, "/p:DefineConstants=\\\"A;B\\\"", false, false, false, true));

        // msbuild.exe reads its own command line and does not take "" as a quote, the ; would split the property
        assertEquals(windows("\"msbuild.exe", "/p:DefineConstants=\"A;B\"", "&&", "exit", "%%ERRORLEVEL%%\""),
                run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void escapedQuotesAsUsersWroteThem(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("ProductVersion", "226.110.3081"),
                new StringParameterDefinition("BinariesDirectory", "C:\\Jenkins\\Files")));
        Run run = run(r, p, new MsBuildBuilder(null, "HybridShell", "/p:Configuration=Release /p:Platform=x86 "
                + "/p:DefineConstants=\\\"ProductVersion=${ProductVersion};ProductCode=*;SourceDirectory=${BinariesDirectory}\\\"", false, false, false, true), null);

        // as 1.44 passed them, reported on https://github.com/jenkinsci/msbuild-plugin/pull/283
        assertEquals(windows("\"msbuild.exe", "/p:Configuration=Release", "/p:Platform=x86",
                "/p:DefineConstants=\"ProductVersion=226.110.3081;ProductCode=*;SourceDirectory=C:\\Jenkins\\Files\"",
                "HybridShell", "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void parameterCannotAddMsBuildSwitchThroughQuotesOrWhiteSpace(JenkinsRule r) throws Exception {
        // msbuild.exe takes "" inside quotes as a literal quote that ends the quotes, and splits at every .NET
        // white space, also tab and no-break space that cmd.exe and Java do not quote
        for (String value : new String[] {"a\" -logger:X,\\\\h\\e.dll", "1\t-logger:\\\\h\\e.dll",
                "1\u00A0-logger:\\\\h\\e.dll", "1\u2007-logger:\\\\h\\e.dll"}) {
            FreeStyleProject p = r.createFreeStyleProject();
            p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("V", value)));
            Run run = run(r, p, new MsBuildBuilder(null, null, "/p:V=${V} /m", false, false, false, true), null);

            if (run.launcher.commands.isEmpty()) {
                r.assertBuildStatus(Result.FAILURE, run.build);
                r.assertLogContains("cannot be passed to msbuild.exe", run.build);
            } else {
                List<String> argv = msBuildArgv(line(run));
                assertEquals(List.of("/p:V=" + value, "/m"), argv, line(run));
            }
        }
    }

    @Test
    @WithJenkins
    void secretThroughAnotherVariableIsMasked(JenkinsRule r) throws Exception {
        r.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(
                new EnvironmentVariablesNodeProperty.Entry("ARGS", "/p:T=${SECRET} /m")));
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new PasswordParameterDefinition("SECRET", "hunter2", null)));
        Run run = run(r, p, new MsBuildBuilder(null, null, "${ARGS} \"${ARGS}\"", false, false, false, true), null);

        assertTrue(line(run).contains(" /p:T=hunter2 /m \"/p:T=hunter2 /m\" "), line(run));
        r.assertLogNotContains("hunter2", run.build);
    }

    @Test
    @WithJenkins
    void dollarStandsForItselfOnce(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("EMPTY", "")));
        Run run = run(r, p, new MsBuildBuilder(null, null, "/p:D=$$$$ \"${EMPTY}\" /m", false, false, false, true),
                null);

        assertEquals(windows("\"msbuild.exe", "/p:D=$$", "/m", "&&", "exit", "%%ERRORLEVEL%%\""),
                run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void parameterCannotAddMsBuildProperty(JenkinsRule r) throws Exception {
        r.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(
                new EnvironmentVariablesNodeProperty.Entry("PROPS", "A=1;B=2")));
        String value = "1;CustomBeforeMicrosoftCommonTargets=\\\\h\\e.targets";
        // in the field, in the default args of the installation and as build variable property
        for (boolean properties : new boolean[] {false, true}) {
            FreeStyleProject p = r.createFreeStyleProject();
            p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("V", value)));
            Run run = run(r, p, new MsBuildBuilder(null, null, properties ? "" : "/p:V=${V};W=%V% /p:${PROPS}",
                    properties, false, false, true), null);

            assertEquals(properties ? List.of("/p:V=" + value)
                    : List.of("/p:V=" + value + ";W=" + value, "/p:A=1;B=2"), msBuildArgv(line(run)), line(run));
            assertTrue(line(run).contains("/p:V=\"" + value + "\""), line(run));
        }

        // escaped quotes around the whole switch
        FreeStyleProject wrapped = r.createFreeStyleProject();
        wrapped.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("V", value)));
        Run whole = run(r, wrapped, new MsBuildBuilder(null, null, "\\\"/p:V=${V}\\\"", false, false, false, true),
                null);
        assertEquals(List.of("/p:V=" + value), msBuildArgv(line(whole)), line(whole));
        assertTrue(line(whole).contains(" /p:V=\"" + value + "\" "), line(whole));

        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new StringParameterDefinition("V", "1;Injected=\"yes\"")));
        Run run = run(r, p, new MsBuildBuilder(null, null, "/p:V=${V}", false, false, false, true), null);
        r.assertBuildStatus(Result.FAILURE, run.build);
        r.assertLogContains("The argument /p:V=${V} cannot be passed to msbuild.exe", run.build);
        assertTrue(run.launcher.commands.isEmpty());
    }

    @Test
    @WithJenkins
    void parameterCannotAddMsBuildPropertyThroughDefaultArgs(JenkinsRule r, @TempDir Path dir) throws Exception {
        Path exe = Files.createFile(dir.resolve("MSBuild.exe"));
        descriptor(r).setInstallations(new MsBuildInstallation("VS", exe.toString(), Collections.emptyList(),
                "/p:V=%V%"));
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("V", "1;Injected=yes")));
        Run run = run(r, p, new MsBuildBuilder("VS", null, "", false, false, false, true), null);

        assertTrue(line(run).contains(" /p:V=\"1;Injected=yes\" "), line(run));

        p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("V", "1;Injected=\"yes\"")));
        run = run(r, p, new MsBuildBuilder("VS", null, "", false, false, false, true), null);
        r.assertBuildStatus(Result.FAILURE, run.build);
        r.assertLogContains("The argument /p:V=%V% cannot be passed to msbuild.exe", run.build);
        assertTrue(run.launcher.commands.isEmpty());
    }

    @Test
    @WithJenkins
    void secretIsMaskedInTheMessageOfAStoppedBuild(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new PasswordParameterDefinition("SECRET", "hunter\" 2", null)));
        Run run = run(r, p, new MsBuildBuilder(null, null, "/t:${SECRET}", false, false, false, true), null);

        r.assertBuildStatus(Result.FAILURE, run.build);
        r.assertLogContains("The argument ****** cannot be passed to msbuild.exe", run.build);
        r.assertLogNotContains("hunter", run.build);
        assertTrue(run.launcher.commands.isEmpty());
    }

    @Test
    @WithJenkins
    void quoteInPropertiesStopsTheBuild(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new StringParameterDefinition("V", "a\" -logger:X,\\\\h\\e.dll")));
        Run run = run(r, p, new MsBuildBuilder(null, null, "", true, false, false, true), null);

        r.assertBuildStatus(Result.FAILURE, run.build);
        r.assertLogContains("cannot be passed to msbuild.exe", run.build);
        assertTrue(run.launcher.commands.isEmpty());
    }

    @Test
    @WithJenkins
    void escapedQuotesCannotInjectCommands(JenkinsRule r) throws Exception {
        // only quotes that pair up around text without cmd.exe metacharacters pass; cmd.exe needs any other quote
        // doubled, which msbuild.exe would take as the end of the quotes, so the build stops
        for (String args : new String[] {"/p:X=\\\"${A}\\\"", "/p:Z=\\\"a\\\"b\\\"", "/p:X=${A}"}) {
            FreeStyleProject p = r.createFreeStyleProject();
            p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("A", "\" & calc & \""),
                    new StringParameterDefinition("B", "%PATH%")));
            Run run = run(r, p, new MsBuildBuilder(null, null, args, false, false, false, true), null);
            r.assertBuildStatus(Result.FAILURE, run.build);
            r.assertLogContains("cannot be passed to msbuild.exe", run.build);
            assertTrue(run.launcher.commands.isEmpty());
        }
        Run run = run(r, new MsBuildBuilder(null, null, "/p:W=\\\"a\\\" c", false, false, false, true));
        assertTrue(line(run).contains(" /p:W=\"a\" c "), line(run));

        // quoted for cmd.exe, and msbuild.exe still reads the one argument that was given
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("B", "%PATH%"),
                new StringParameterDefinition("M", "calc & say \"hi\"")));
        run = run(r, p, new MsBuildBuilder(null, null, "/p:Y=\\\"${B}\\\" /p:T=${M}", false, false, false, true), null);
        assertTrue(line(run).contains(" \"/p:Y=\"\"%\"P\"ATH%\"\"\" \"/p:T=calc & say \"\"hi\"\"\" "), line(run));
        assertEquals(List.of("/p:Y=\"%PATH%\"", "/p:T=calc & say \"hi\""), msBuildArgv(line(run)));

        // text after such a quote would be outside the quotes for msbuild.exe
        assertEquals(1, MsBuildBuilder.misreadArgument(new ArgumentListBuilder("msbuild.exe", "/p:T=say \"hi\" & calc")));
    }

    @Test
    @WithJenkins
    void quotedOrBlankProjectFile(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, "\"C:\\a b\\x.sln\"", "", false, false, false, true));
        assertEquals(windows("\"msbuild.exe", "\"C:\\a b\\x.sln\"", "&&", "exit", "%%ERRORLEVEL%%\""),
                run.launcher.lastCommand());

        // a lone or unbalanced quote is not a quoted path; msbuild.exe could not get it as written
        for (String file : new String[] {"\"x.sln", "\""}) {
            run = run(r, new MsBuildBuilder(null, file, "", false, false, false, true));
            r.assertBuildStatus(Result.FAILURE, run.build);
            r.assertLogContains("cannot be passed to msbuild.exe", run.build);
            assertTrue(run.launcher.commands.isEmpty());
        }

        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("F", " ")));
        run = run(r, p, new MsBuildBuilder(null, "${F}", "", false, false, false, true), null);
        assertEquals(windows("\"msbuild.exe", "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void embeddedParameterValueStaysOneArgument(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new StringParameterDefinition("VERSION", "1 -logger:X,\\\\host\\evil.dll"),
                new StringParameterDefinition("NOTE", "a\r\nb"), new StringParameterDefinition("EMPTY", "")));
        Run run = run(r, p, new MsBuildBuilder(null, null, "/p:V=${VERSION} /p:N=${NOTE} ${EMPTY} /m",
                false, false, false, true), null);

        assertEquals(windows("\"msbuild.exe", "/p:V=\"1 -logger:X,\\\\host\\evil.dll\"", "\"/p:N=a b\"", "/m",
                "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void configuredVariableHoldsSeveralArguments(JenkinsRule r) throws Exception {
        // #286: switches kept in one variable or parameter, as before 1.45; quoted it stays one argument
        r.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(
                new EnvironmentVariablesNodeProperty.Entry("MSBUILD_ARGS", "/p:A=1 \"/p:B=x y\" /t:Rebuild"),
                new EnvironmentVariablesNodeProperty.Entry("DIR", "C:\\my dir")));
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("PARAM", "/p:C=1 /m")));
        Run run = run(r, p, new MsBuildBuilder(null, null,
                "\"/p:Q=1\" ${MSBUILD_ARGS} %msbuild_args% /p:D=${DIR} ${PARAM} \"${PARAM}\"",
                false, false, false, true), null);

        assertEquals(windows("\"msbuild.exe", "/p:Q=1", "/p:A=1", "\"/p:B=x y\"", "/t:Rebuild", "/p:A=1",
                "\"/p:B=x y\"", "/t:Rebuild", "\"/p:D=C:\\my dir\"", "/p:C=1", "/m", "\"/p:C=1 /m\"",
                "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void configuredVariableAsReportedSplitsUnlessQuoted(JenkinsRule r) throws Exception {
        r.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(
                new EnvironmentVariablesNodeProperty.Entry("MSBUILD_ARGS", "/nologo /nr:false /p:platform=\"any cpu\" "
                        + "/p:configuration=\"release\" /verbosity:minimal /t:Build"),
                new EnvironmentVariablesNodeProperty.Entry("DIR", "C:\\my dir\\a.sln")));
        Run run = run(r, new MsBuildBuilder(null, null, "$MSBUILD_ARGS \"${DIR}\" \"%DIR%\"",
                false, false, false, true));

        assertEquals(windows("\"msbuild.exe", "/nologo", "/nr:false", "\"/p:platform=any cpu\"",
                "/p:configuration=release", "/verbosity:minimal", "/t:Build", "\"C:\\my dir\\a.sln\"",
                "\"C:\\my dir\\a.sln\"", "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void partialOrUnknownReferenceStaysOneArgument(JenkinsRule r) throws Exception {
        r.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(
                new EnvironmentVariablesNodeProperty.Entry("A", "/p:X=1 /m"),
                new EnvironmentVariablesNodeProperty.Entry("A.B", "/p:D=1 /v:m"),
                new EnvironmentVariablesNodeProperty.Entry("EMPTY", ""),
                new EnvironmentVariablesNodeProperty.Entry("LINES", "/p:A=1\r\n/p:B=2\t/m"),
                new EnvironmentVariablesNodeProperty.Entry("QL", "/p:A=\"x\r\ny\" /v:m"),
                new EnvironmentVariablesNodeProperty.Entry("META", "/p:A=1 & calc.exe | x > y")));
        // only a whole, unquoted, known reference splits; cmd.exe metacharacters in the parts stay quoted
        Run run = run(r, new MsBuildBuilder(null, null,
                "${A}${NOPE} $A;x %A:~0,5% ${NOPE} $NOPE ${A.B} ${EMPTY} ${LINES} ${QL} ${META}",
                false, false, false, true));

        assertEquals(windows("\"msbuild.exe", "\"/p:X=1 /m${NOPE}\"", "\"/p:X=1 /m;x\"", "/p:X=",
                "${NOPE}", "$NOPE", "/p:D=1", "/v:m", "/p:A=1", "/p:B=2", "/m", "\"/p:A=x y\"", "/v:m",
                "/p:A=1", "\"&\"", "calc.exe", "\"|\"", "x", "\">\"", "y",
                "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void parameterInsideConfiguredVariableCannotAddSwitches(JenkinsRule r) throws Exception {
        // Jenkins puts the parameter value into MSBUILD_ARGS before the builder sees it
        r.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(
                new EnvironmentVariablesNodeProperty.Entry("MSBUILD_ARGS", "/p:V=${VERSION} /t:Build")));
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new StringParameterDefinition("VERSION", "1 -logger:X,\\\\host\\evil.dll")));
        Run run = run(r, p, new MsBuildBuilder(null, null, "${MSBUILD_ARGS}", false, false, false, true), null);

        assertEquals(windows("\"msbuild.exe", "\"/p:V=1 -logger:X,\\\\host\\evil.dll /t:Build\"",
                "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());

        FreeStyleProject plain = r.createFreeStyleProject();
        plain.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("VERSION", "1.0")));
        run = run(r, plain, new MsBuildBuilder(null, null, "${MSBUILD_ARGS}", false, false, false, true), null);

        assertEquals(windows("\"msbuild.exe", "/p:V=1.0", "/t:Build", "&&", "exit", "%%ERRORLEVEL%%\""),
                run.launcher.lastCommand());
    }

    @Test
    @WithJenkins
    void buildVariableWithoutEnvironmentSplits(JenkinsRule r) throws Exception {
        // like a matrix axis: a build variable only, so %AXIS_ARGS% stays as cmd.exe would leave it
        Run run = run(r, new MsBuildBuilder(null, null, "${AXIS_ARGS} $AXIS_ARGS %AXIS_ARGS%",
                false, false, false, true));

        assertEquals(windows("\"msbuild.exe", "/p:A=1", "/m", "/p:A=1", "/m", "\"%\"A\"XIS_ARGS%\"",
                "&&", "exit", "%%ERRORLEVEL%%\""), run.launcher.lastCommand());
    }

    @TestExtension("buildVariableWithoutEnvironmentSplits")
    public static class AxisVariable extends BuildVariableContributor {
        @Override
        public void buildVariablesFor(AbstractBuild build, Map<String, String> variables) {
            variables.put("AXIS_ARGS", "/p:A=1 /m");
        }
    }

    @Test
    @WithJenkins
    void wholeWindowsVariableInDefaultArgsSplits(JenkinsRule r, @TempDir Path dir) throws Exception {
        // 1.43 passed default args to cmd.exe as written, so cmd.exe expanded %EXTRA% into several arguments
        r.jenkins.getGlobalNodeProperties().add(new EnvironmentVariablesNodeProperty(
                new EnvironmentVariablesNodeProperty.Entry("EXTRA", "/p:A=1 /m")));
        Path exe = Files.createFile(dir.resolve("MSBuild.exe"));
        descriptor(r).setInstallations(new MsBuildInstallation("VS", exe.toString(), Collections.emptyList(),
                "%extra% \"%EXTRA%\" ${EXTRA}"));

        Run run = run(r, new MsBuildBuilder("VS", null, "", false, false, false, true));

        r.assertBuildStatusSuccess(run.build);
        assertTrue(line(run).contains(" /p:A=1 /m \"/p:A=1 /m\" ${EXTRA} "), line(run));
    }

    @Test
    @WithJenkins
    void wholeSecretStaysOneMaskedArgument(JenkinsRule r) throws Exception {
        // split, its words would show in the log and filters of its value would miss them
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new PasswordParameterDefinition("SECRET", "/m /p:T=hunter2", null)));
        Run run = run(r, p, new MsBuildBuilder(null, null, "%secret% ${secret}", false, false, false, true), null);

        assertTrue(line(run).contains(" \"/m /p:T=hunter2\" \"/m /p:T=hunter2\" "), line(run));
        r.assertLogNotContains("hunter2", run.build);
    }

    @Test
    @WithJenkins
    void secretsInArgumentsAreMaskedInLog(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new PasswordParameterDefinition("SECRET", "hunter2", null)));
        Run run = run(r, p, new MsBuildBuilder(null, null, "/p:Token=${SECRET} /m", false, false, false, true), null);

        assertTrue(line(run).contains(" /p:Token=hunter2 "), "msbuild still gets the value");
        r.assertLogNotContains("hunter2", run.build);
        r.assertLogContains("****** /m", run.build);
    }

    @Test
    void referencesAny() {
        Set<String> secrets = Set.of("SECRET");
        assertTrue(MsBuildBuilder.referencesAny("/p:T=${SECRET}", secrets));
        assertTrue(MsBuildBuilder.referencesAny("/p:T=$SECRET", secrets));
        assertFalse(MsBuildBuilder.referencesAny("/p:T=${SECRETS} $OTHER", secrets));
        assertTrue(MsBuildBuilder.referencesAny("/p:T=%SECRET%", secrets));
        assertFalse(MsBuildBuilder.referencesAny("/p:T=%SECRETS%", secrets));
        assertTrue(MsBuildBuilder.referencesAny("/p:T=%secret%", secrets));
        assertTrue(MsBuildBuilder.referencesAny("/p:T=%Secret:~0,3%", secrets));
        // %x% may be unknown, then %SECRET% expands
        assertTrue(MsBuildBuilder.referencesAny("/p:T=%x%SECRET%", secrets));
        assertTrue(MsBuildBuilder.referencesAny("/p:T=%${NAME}%", secrets));
        assertFalse(MsBuildBuilder.referencesAny("/p:T=%${NAME}%", Set.of()));
    }

    @Test
    void expandWindowsVariables() {
        assertEquals("MyProject.sln", windowsVariables("%name%.sln"));
        assertEquals("%NO_SUCH%", windowsVariables("%NO_SUCH%"));
        assertEquals("%NO_SUCH:~1%", windowsVariables("%NO_SUCH:~1%"));
        assertEquals("Proj", windowsVariables("%NAME:~2,4%"));
        assertEquals("ject", windowsVariables("%NAME:~-4%"));
        assertEquals("MyProj", windowsVariables("%NAME:~0,-3%"));
        assertEquals("", windowsVariables("%NAME:~20,2%"));
        assertEquals("", windowsVariables("%NAME:~4,-9%"));
        assertEquals("MyProject", windowsVariables("%NAME:~-20,99%"));
        assertEquals("MyApp", windowsVariables("%NAME:project=App%"));
        assertEquals("Mx$1Project", windowsVariables("%NAME:y=x$1%"));
        assertEquals("Xject", windowsVariables("%NAME:*pro=X%"));
        assertEquals("MyProject", windowsVariables("%NAME:*zz=X%"));
        assertEquals("MyProject", windowsVariables("%NAME:*=X%"));
        assertEquals("%NAME:=X%", windowsVariables("%NAME:=X%"));
        assertEquals("%NAME:x%", windowsVariables("%NAME:x%"));
        assertEquals(".sln", windowsVariables("%EMPTY%.sln"));
        assertEquals("50%", windowsVariables("50%"));
        assertEquals("50%;Out=MyProject", windowsVariables("50%;Out=%NAME%"));
        assertEquals("%NO_SUCH" + "MyProject", windowsVariables("%NO_SUCH%NAME%"));
        assertEquals("MyProjectNAME%", windowsVariables("%NAME%NAME%"));
        // only the text around the variables goes through the ${NAME} expansion
        assertEquals("[a]MyProject[b]", MsBuildBuilder.expandWindowsVariables("a%NAME%b", ENV, t -> "[" + t + "]"));
        assertEquals("[a%NO_SUCH%b]", MsBuildBuilder.expandWindowsVariables("a%NO_SUCH%b", ENV, t -> "[" + t + "]"));
        // %${X}% looks up the variable named by X, like cmd.exe after ${X} was expanded
        UnaryOperator<String> x = t -> t.replace("${X}", "NAME").replace("${N}", "4");
        assertEquals("MyProject Proj", MsBuildBuilder.expandWindowsVariables("%${X}% %NAME:~2,${N}%", ENV, x));
    }

    private static final EnvVars ENV = new EnvVars("NAME", "MyProject", "EMPTY", "");

    private static String windowsVariables(String template) {
        return MsBuildBuilder.expandWindowsVariables(template, ENV, UnaryOperator.identity());
    }

    @Test
    @WithJenkins
    void shortSecretDoesNotMaskOtherArguments(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new PasswordParameterDefinition("PIN", "1", null)));
        Run run = run(r, p, new MsBuildBuilder(null, null, "/p:Pin=${PIN} /p:A=1 /m:1", false, false, false, true),
                null);

        r.assertLogContains("****** /p:A=1 /m:1", run.build);
    }

    @Test
    @WithJenkins
    void secretInProjectFileIsMasked(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(new PasswordParameterDefinition("TOKEN", "hunter2", null)));
        Run run = run(r, p, new MsBuildBuilder(null, "\\\\srv\\${TOKEN}\\app.sln", "", false, false, false, true),
                null);

        assertTrue(line(run).contains("hunter2"), "msbuild still gets the value");
        r.assertLogNotContains("hunter2", run.build);
    }

    @Test
    @WithJenkins
    void parameterValuesCannotInjectCommands(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new StringParameterDefinition("A", "x&calc"), new StringParameterDefinition("B", "%PATH%")));
        Run run = run(r, p, new MsBuildBuilder(null, null, "/p:C=${A}|more", true, false, false, true), null);

        // quoted, so cmd.exe passes & and | through; %"P"ATH% is not expanded, msbuild drops the quotes
        assertTrue(line(run).contains(" \"/p:C=x&calc|more\" "), line(run));
        assertTrue(line(run).contains(" \"/p:A=x&calc;B=%\"P\"ATH%\" "), line(run));
    }

    @Test
    @WithJenkins
    void buildVariablesAsPropertiesWithoutVariablesAddsNothing(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, null, "", true, false, false, true));

        assertFalse(String.join(" ", run.launcher.lastCommand()).contains("/p:"));
    }

    @Test
    @WithJenkins
    void buildVariablesAsPropertiesJoinsAllVariables(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.addProperty(new ParametersDefinitionProperty(
                new StringParameterDefinition("A", "1"), new StringParameterDefinition("B", "2")));
        Run run = run(r, p, new MsBuildBuilder(null, null, "", true, false, false, true), null);

        assertTrue(line(run).contains(" \"/p:A=1;B=2\" "), line(run));
    }

    @Test
    @WithJenkins
    void runsInModuleRootWhenProjectFileExists(JenkinsRule r) throws Exception {
        FreeStyleProject p = r.createFreeStyleProject();
        p.getBuildersList().add(new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                    throws IOException, InterruptedException {
                build.getWorkspace().child("app.sln").write("", "UTF-8");
                return true;
            }
        });
        Run run = run(r, p, new MsBuildBuilder(null, "app.sln", "", false, false, false, true), null);

        assertEquals(run.build.getModuleRoot(), run.launcher.dirs.get(0));
    }

    @Test
    @WithJenkins
    void runsInWorkspaceWhenProjectFileIsMissing(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, "missing.sln", "", false, false, false, true));

        assertEquals(run.build.getWorkspace(), run.launcher.dirs.get(0));
    }

    @Test
    @WithJenkins
    void nonZeroExitFailsBuild(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, null, "", false, false, false, true), l -> l.exitCode = 1);

        r.assertBuildStatus(Result.FAILURE, run.build);
    }

    @Test
    @WithJenkins
    void continueOnBuildFailure(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, null, "", false, true, false, true), l -> l.exitCode = 1);

        r.assertBuildStatusSuccess(run.build);
    }

    @Test
    @WithJenkins
    void unstableIfWarnings(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, null, "", false, false, true, true),
                l -> l.output = "Foo.cs(1,2): warning CS0168: unused\nBuild succeeded.\n    1 Warning(s)\n    0 Error(s)\n");

        r.assertBuildStatus(Result.UNSTABLE, run.build);
        r.assertLogContains("> Set build UNSTABLE because there are warnings.", run.build);
        r.assertLogContains("    1 Warning(s)", run.build);
        try (InputStream log = run.build.getLogInputStream()) {
            assertTrue(new String(log.readAllBytes(), StandardCharsets.UTF_8).contains(ConsoleNote.PREAMBLE_STR),
                    "output goes through the annotator");
        }
    }

    @Test
    @WithJenkins
    void unstableIfWarningsWithoutSummary(JenkinsRule r) throws Exception {
        // /clp:NoSummary or a localized summary ("1 Warnung(en)")
        Run run = run(r, new MsBuildBuilder(null, null, "", false, false, true, true),
                l -> l.output = "Foo.cs(1,2): warning CS0168: unused\n    1 Warnung(en)\n");

        r.assertBuildStatus(Result.UNSTABLE, run.build);
    }

    @Test
    @WithJenkins
    void lastLineWithoutNewlineIsProcessed(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, null, "", false, false, true, true),
                l -> l.output = "Build succeeded.\n    2 Warning(s)");

        r.assertBuildStatus(Result.UNSTABLE, run.build);
        r.assertLogContains("    2 Warning(s)", run.build);
    }

    @Test
    @WithJenkins
    void warningsAreIgnoredUnlessRequested(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, null, "", false, false, false, true),
                l -> l.output = "    1 Warning(s)\n");

        r.assertBuildStatusSuccess(run.build);
    }

    @Test
    @WithJenkins
    void unstableIfWarningsStaysSuccessWithoutWarnings(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, null, "", false, false, true, true),
                l -> l.output = "    0 Warning(s)\n");

        r.assertBuildStatusSuccess(run.build);
    }

    @Test
    @WithJenkins
    void unixAgentIsReported(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, null, "", false, false, false, false), l -> l.unix = true);

        r.assertBuildStatus(Result.FAILURE, run.build);
        r.assertLogContains("Unable to use this plugin on this kind of operating system", run.build);
        assertTrue(run.launcher.commands.isEmpty());
    }

    @Test
    @WithJenkins
    void launchFailureFailsBuild(JenkinsRule r) throws Exception {
        Run run = run(r, new MsBuildBuilder(null, null, "", false, true, false, true),
                l -> l.failure = new IOException("boom"));

        // continueOnBuildFailure does not mask a launch failure
        r.assertBuildStatus(Result.FAILURE, run.build);
    }

    // --- helpers ------------------------------------------------------------

    private static MsBuildBuilder.DescriptorImpl descriptor(JenkinsRule r) {
        return r.jenkins.getDescriptorByType(MsBuildBuilder.DescriptorImpl.class);
    }

    /** The command as launched: everything after {@code /C} is one argument. */
    /**
     * What msbuild.exe on .NET Framework makes of the command: cmd.exe /C strips the outer quotes and ends the
     * command at {@code &&}; XMake.Main splits Environment.CommandLine with QuotingUtilities.SplitUnquoted, and the
     * switches are unquoted with QuotingUtilities.Unquote (both ported from dotnet/msbuild). Commands without cmd.exe
     * variables only.
     */
    static List<String> msBuildArgv(String windowsCommand) {
        String line = windowsCommand.substring(1, windowsCommand.lastIndexOf(" && exit"));
        List<String> pieces = new ArrayList<>();
        StringBuilder piece = new StringBuilder();
        boolean quoted = false;
        int backslashes = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\') {
                piece.append(c);
                backslashes++;
                continue;
            }
            if (c == '"') {
                piece.append(c);
                if (backslashes % 2 == 0) {
                    if (quoted && i < line.length() - 1 && line.charAt(i + 1) == '"') {
                        piece.append('"');
                        i++;
                    }
                    quoted = !quoted;
                }
            } else if (!quoted && MsBuildBuilder.isDotNetWhiteSpace(c)) {
                pieces.add(piece.toString());
                piece.setLength(0);
            } else {
                piece.append(c);
            }
            backslashes = 0;
        }
        pieces.add(piece.toString());
        List<String> argv = new ArrayList<>();
        for (String p : pieces.subList(1, pieces.size())) {
            if (!p.isEmpty()) {
                argv.add(unquote(p));
            }
        }
        return argv;
    }

    private static String unquote(String input) {
        StringBuilder out = new StringBuilder();
        boolean quoted = false;
        int backslashes = 0;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '\\') {
                backslashes++;
            } else if (c == '"') {
                out.append("\\".repeat(backslashes / 2));
                if (backslashes % 2 == 0) {
                    if (quoted && i < input.length() - 1 && input.charAt(i + 1) == '"') {
                        out.append('"');
                        i++;
                    }
                    quoted = !quoted;
                } else {
                    out.append('"');
                }
                backslashes = 0;
            } else {
                out.append("\\".repeat(backslashes)).append(c);
                backslashes = 0;
            }
        }
        return out.append("\\".repeat(backslashes)).toString();
    }

    private static List<String> windows(String... parts) {
        return List.of("cmd.exe", "/C", String.join(" ", parts));
    }

    private static String line(Run run) {
        List<String> cmd = run.launcher.lastCommand();
        assertEquals(3, cmd.size(), cmd.toString());
        return cmd.get(2);
    }

    private record Run(FreeStyleBuild build, RecordingLauncher launcher) {
    }

    private interface Setup {
        void apply(RecordingLauncher launcher);
    }

    private static Run run(JenkinsRule r, MsBuildBuilder builder) throws Exception {
        return run(r, r.createFreeStyleProject(), builder, null);
    }

    private static Run run(JenkinsRule r, MsBuildBuilder builder, Setup setup) throws Exception {
        return run(r, r.createFreeStyleProject(), builder, setup);
    }

    private static Run run(JenkinsRule r, MsBuildBuilder builder, Setup setup, Charset charset) throws Exception {
        return run(r, r.createFreeStyleProject(), builder, setup, charset);
    }

    private static Run run(JenkinsRule r, FreeStyleProject p, MsBuildBuilder builder, Setup setup) throws Exception {
        return run(r, p, builder, setup, null);
    }

    /** Runs {@code builder} inside a real build, but with a launcher that only records the command. */
    private static Run run(JenkinsRule r, FreeStyleProject p, MsBuildBuilder builder, Setup setup, Charset charset)
            throws Exception {
        RecordingLauncher[] launcher = new RecordingLauncher[1];
        Builder wrapper = new TestBuilder() {
            @Override
            public boolean perform(AbstractBuild<?, ?> build, Launcher l, BuildListener listener)
                    throws InterruptedException, IOException {
                launcher[0] = new RecordingLauncher(listener);
                if (setup != null) {
                    setup.apply(launcher[0]);
                }
                AbstractBuild<?, ?> b = build;
                if (charset != null) {
                    b = org.mockito.Mockito.spy(build);
                    org.mockito.Mockito.doReturn(charset).when(b).getCharset();
                }
                return builder.perform(b, launcher[0], listener);
            }
        };
        p.getBuildersList().add(wrapper);
        ParametersDefinitionProperty params = p.getProperty(ParametersDefinitionProperty.class);
        FreeStyleBuild build = params == null
                ? p.scheduleBuild2(0).get()
                : p.scheduleBuild2(0, new ParametersAction(params.getParameterDefinitions().stream()
                        .map(d -> d.getDefaultParameterValue()).toList())).get();
        return new Run(build, launcher[0]);
    }
}
