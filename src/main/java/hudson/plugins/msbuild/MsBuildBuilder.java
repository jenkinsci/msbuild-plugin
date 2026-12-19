/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2014, Kyle Sweeney, Gregory Boissinot and other contributors
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package hudson.plugins.msbuild;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import hudson.*;
import hudson.model.*;
import hudson.tasks.BuildStepDescriptor;
import hudson.tasks.Builder;
import hudson.tools.ToolInstallation;
import hudson.util.ArgumentListBuilder;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.nio.charset.Charset;

/**
 * @author kyle.sweeney@valtech.com
 */
public class MsBuildBuilder extends Builder {

    private static final Map<String, Integer> CHARSET_CODE_MAP = new HashMap<>();
    /** an argument that is only {@code ${NAME}}, {@code $NAME} or {@code %NAME%} */
    private static final Pattern WHOLE_VARIABLE = Pattern.compile("\\$\\{([\\w.]+)\\}|\\$(\\w+)|%([^%\r\n:]+)%");
    /** switches whose parameters are {@code name=value} pairs that msbuild.exe splits at {@code ;} and {@code ,} */
    private static final Pattern PROPERTY_SWITCH = Pattern.compile("(?i)(?:--?|/)(?:p|property|rp|restoreproperty):");
    /** cmd.exe variable reference like {@code %JOB_BASE_NAME%}, {@code %NAME:~0,8%} or {@code %NAME:a=b%}. */
    private static final Pattern WINDOWS_VARIABLE = Pattern.compile("%([^%\r\n:]+)(?::([^%\r\n]*))?%");
    private static final Pattern SUBSTRING =Pattern.compile("~(-?\\d{1,9})(?:,(-?\\d{1,9}))?");

    static {
        CHARSET_CODE_MAP.put("UTF-8", 65001);
        CHARSET_CODE_MAP.put("IBM437", 437);
        CHARSET_CODE_MAP.put("IBM850", 850);
        CHARSET_CODE_MAP.put("IBM852", 852);
        CHARSET_CODE_MAP.put("SHIFT_JIS", 932);
        CHARSET_CODE_MAP.put("US-ASCII", 20127);
        CHARSET_CODE_MAP.put("EUC-JP", 20932);
        CHARSET_CODE_MAP.put("ISO-8859-1", 28591);
        CHARSET_CODE_MAP.put("ISO-8859-2", 28592);
        CHARSET_CODE_MAP.put("IBM00858", 858);
        CHARSET_CODE_MAP.put("IBM775", 775);
        CHARSET_CODE_MAP.put("IBM855", 855);
        CHARSET_CODE_MAP.put("IBM857", 857);
        CHARSET_CODE_MAP.put("ISO-8859-4", 28594);
        CHARSET_CODE_MAP.put("ISO-8859-5", 28595);
        CHARSET_CODE_MAP.put("ISO-8859-7", 28597);
        CHARSET_CODE_MAP.put("ISO-8859-9", 28599);
        CHARSET_CODE_MAP.put("ISO-8859-13", 28603);
        CHARSET_CODE_MAP.put("ISO-8859-15", 28605);
        CHARSET_CODE_MAP.put("KOI8-R", 20866);
        CHARSET_CODE_MAP.put("KOI8-U", 21866);
        CHARSET_CODE_MAP.put("WINDOWS-1250", 1250);
        CHARSET_CODE_MAP.put("WINDOWS-1251", 1251);
        CHARSET_CODE_MAP.put("WINDOWS-1252", 1252);
        CHARSET_CODE_MAP.put("WINDOWS-1253", 1253);
        CHARSET_CODE_MAP.put("WINDOWS-1254", 1254);
        CHARSET_CODE_MAP.put("WINDOWS-1257", 1257);
        CHARSET_CODE_MAP.put("BIG5", 950);
        CHARSET_CODE_MAP.put("EUC-KR", 51949);
        CHARSET_CODE_MAP.put("GB18030", 54936);
        CHARSET_CODE_MAP.put("GB2312", 936);
        CHARSET_CODE_MAP.put("IBM-THAI", 20838);
        CHARSET_CODE_MAP.put("IBM01140", 1140);
        CHARSET_CODE_MAP.put("IBM01141", 1141);
        CHARSET_CODE_MAP.put("IBM01142", 1142);
        CHARSET_CODE_MAP.put("IBM01143", 1143);
        CHARSET_CODE_MAP.put("IBM01144", 1144);
        CHARSET_CODE_MAP.put("IBM01145", 1145);
        CHARSET_CODE_MAP.put("IBM01146", 1146);
        CHARSET_CODE_MAP.put("IBM01147", 1147);
        CHARSET_CODE_MAP.put("IBM01148", 1148);
        CHARSET_CODE_MAP.put("IBM01149", 1149);
        CHARSET_CODE_MAP.put("IBM037", 37);
        CHARSET_CODE_MAP.put("IBM1026", 1026);
        CHARSET_CODE_MAP.put("IBM273", 20273);
        CHARSET_CODE_MAP.put("IBM277", 20277);
        CHARSET_CODE_MAP.put("IBM278", 20278);
        CHARSET_CODE_MAP.put("IBM280", 20280);
        CHARSET_CODE_MAP.put("IBM284", 20284);
        CHARSET_CODE_MAP.put("IBM285", 20285);
        CHARSET_CODE_MAP.put("IBM297", 20297);
        CHARSET_CODE_MAP.put("IBM420", 20420);
        CHARSET_CODE_MAP.put("IBM424", 20424);
        CHARSET_CODE_MAP.put("IBM500", 500);
        CHARSET_CODE_MAP.put("IBM860", 860);
        CHARSET_CODE_MAP.put("IBM861", 861);
        CHARSET_CODE_MAP.put("IBM863", 863);
        CHARSET_CODE_MAP.put("IBM864", 864);
        CHARSET_CODE_MAP.put("IBM865", 865);
        CHARSET_CODE_MAP.put("IBM869", 869);
        CHARSET_CODE_MAP.put("IBM870", 870);
        CHARSET_CODE_MAP.put("IBM871", 20871);
        CHARSET_CODE_MAP.put("ISO-2022-JP", 50220);
        CHARSET_CODE_MAP.put("ISO-2022-KR", 50225);
        CHARSET_CODE_MAP.put("ISO-8859-3", 28593);
        CHARSET_CODE_MAP.put("ISO-8859-6", 28596);
        CHARSET_CODE_MAP.put("ISO-8859-8", 28598);
        CHARSET_CODE_MAP.put("WINDOWS-1255", 1255);
        CHARSET_CODE_MAP.put("WINDOWS-1256", 1256);
        CHARSET_CODE_MAP.put("WINDOWS-1258", 1258);
    }

    /**
     * GUI fields
     */
    private final String msBuildName;
    private final String msBuildFile;
    private final String cmdLineArgs;
    private final boolean buildVariablesAsProperties;
    @SuppressFBWarnings(value = "UUF_UNUSED_FIELD", justification = "Retain for compatibility")
    private transient boolean continueOnBuilFailure;
    private final boolean continueOnBuildFailure;
    private final boolean unstableIfWarnings;
    private final boolean doNotUseChcpCommand;

    /**
     * When this builder is created in the project configuration step,
     * the builder object will be created from the strings below.
     *
     * @param msBuildName                The Visual Studio logical name
     * @param msBuildFile                The name/location of the MSBuild file
     * @param cmdLineArgs                Whitespace separated list of command line
     *                                   arguments
     * @param buildVariablesAsProperties If true, pass build variables as properties
     *                                   to MSBuild
     * @param continueOnBuildFailure     If true, job will continue dispite of
     *                                   MSBuild build failure
     * @param unstableIfWarnings         If true, job will be unstable if there are
     *                                   warnings
     */
    @Deprecated
    public MsBuildBuilder(String msBuildName, String msBuildFile, String cmdLineArgs,
            boolean buildVariablesAsProperties, boolean continueOnBuildFailure, boolean unstableIfWarnings) {
        // By default, doNotUseChcpCommand=false
        this(msBuildName, msBuildFile, cmdLineArgs, buildVariablesAsProperties, continueOnBuildFailure,
                unstableIfWarnings, false);
    }

    /**
     * When this builder is created in the project configuration step,
     * the builder object will be created from the strings below.
     *
     * @param msBuildName                The Visual Studio logical name
     * @param msBuildFile                The name/location of the MSBuild file
     * @param cmdLineArgs                Whitespace separated list of command line
     *                                   arguments
     * @param buildVariablesAsProperties If true, pass build variables as properties
     *                                   to MSBuild
     * @param continueOnBuildFailure     If true, job will continue dispite of
     *                                   MSBuild build failure
     * @param unstableIfWarnings         If true, job will be unstable if there are
     *                                   warnings
     * @param doNotUseChcpCommand        If true, job will not use chcp command
     *                                   before running msbuild
     */
    @DataBoundConstructor
    public MsBuildBuilder(String msBuildName, String msBuildFile, String cmdLineArgs,
            boolean buildVariablesAsProperties, boolean continueOnBuildFailure, boolean unstableIfWarnings,
            boolean doNotUseChcpCommand) {
        this.msBuildName = msBuildName;
        this.msBuildFile = msBuildFile;
        this.cmdLineArgs = cmdLineArgs;
        this.buildVariablesAsProperties = buildVariablesAsProperties;
        this.continueOnBuildFailure = continueOnBuildFailure;
        this.unstableIfWarnings = unstableIfWarnings;
        this.doNotUseChcpCommand = doNotUseChcpCommand;
    }

    public String getMsBuildFile() {
        return msBuildFile;
    }

    public String getMsBuildName() {
        return msBuildName;
    }

    public String getCmdLineArgs() {
        return cmdLineArgs;
    }

    public boolean getBuildVariablesAsProperties() {
        return buildVariablesAsProperties;
    }

    public boolean getContinueOnBuildFailure() {
        return continueOnBuildFailure;
    }

    public boolean getUnstableIfWarnings() {
        return unstableIfWarnings;
    }

    public boolean getDoNotUseChcpCommand() {
        return doNotUseChcpCommand;
    }

    public MsBuildInstallation getMsBuild() {
        DescriptorImpl descriptor = (DescriptorImpl) getDescriptor();
        for (MsBuildInstallation i : descriptor.getInstallations()) {
            if (msBuildName != null && i.getName().equals(msBuildName))
                return i;
        }

        return null;
    }

    @Override
    public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
            throws InterruptedException, IOException {
        if (launcher.isUnix()) {
            listener.fatalError("Unable to use this plugin on this kind of operating system");
            return false;
        }
        ArgumentListBuilder args = new ArgumentListBuilder();
        String execName = "msbuild.exe";
        MsBuildInstallation ai = getMsBuild();

        if (ai == null) {
            if (Util.fixEmptyAndTrim(msBuildName) != null && !msBuildName.equals("(Default)")) {
                // renamed or removed in the tool configuration; the PATH may hold another MSBuild version
                listener.getLogger().println("MSBuild installation '" + msBuildName
                        + "' is not configured, using msbuild.exe from the PATH");
            }
            listener.getLogger().println("Path To MSBuild.exe: " + execName);
            args.add(execName);
        } else {
            EnvVars env = build.getEnvironment(listener);
            Node node = Computer.currentComputer().getNode();
            if (node == null) {
                // without it the command would run without msbuild.exe
                listener.fatalError("The node of this build is no longer available");
                return false;
            }
            ai = ai.forNode(node, listener);
            ai = ai.forEnvironment(env);
            String pathToMsBuild = getToolFullPath(launcher, ai.getHome(), execName);
            FilePath exec = new FilePath(launcher.getChannel(), pathToMsBuild);

            if (!exec.exists()) {
                listener.fatalError(pathToMsBuild + " doesn't exist");
                return false;
            }

            listener.getLogger().println("Path To MSBuild.exe: " + pathToMsBuild);
            args.add(pathToMsBuild);

            if (ai.getDefaultArgs() != null) {
                // cmd.exe expanded %NAME% here before the command quoted %, ${NAME} never was
                Set<String> secrets = build.getSensitiveBuildVariables();
                Map<String, String> buildVariables = build.getBuildVariables();
                Set<String> values = secretValues(secrets, env, buildVariables);
                BitSet quotedTokens = new BitSet();
                String[] templates = tokenizeArgs(ai.getDefaultArgs(), quotedTokens);
                for (int i = 0; i < templates.length; i++) {
                    String template = templates[i];
                    String[] parts = quotedTokens.get(i) ? null
                            : splitWholeVariable(template, env, buildVariables, secrets, true);
                    if (parts == null) {
                        parts = new String[] {expandArgument(template,
                                t -> expandWindowsVariables(t, env, UnaryOperator.identity()).replaceAll("[\r\n]+", " "))};
                    }
                    if (parts.length == 1 && parts[0] == null) {
                        listener.fatalError("The argument %s cannot be passed to msbuild.exe: a variable in it holds a"
                                + " double quote together with ; or , and would add properties of its own", template);
                        build.setResult(Result.FAILURE);
                        return false;
                    }
                    for (String arg : parts) {
                        if (!arg.isEmpty()) {
                            args.add(arg, showsSecret(template, arg, secrets, values));
                        }
                    }
                }
            }
        }

        EnvVars env = build.getEnvironment(listener);
        Set<String> secrets = build.getSensitiveBuildVariables();
        // every call asks all BuildVariableContributors again
        Map<String, String> buildVariables = build.getBuildVariables();
        Set<String> values = secretValues(secrets, env, buildVariables);
        // split before expanding, so a value inside an argument like /p:V=${VERSION} cannot add switches like -logger:
        BitSet quotedTokens = new BitSet();
        String[] templates = tokenizeArgs(cmdLineArgs.replaceAll("[\t\r\n]+", " "), quotedTokens);
        for (int i = 0; i < templates.length; i++) {
            String template = templates[i];
            // "${NAME}" quoted in the field stays one argument
            String[] parts = quotedTokens.get(i) ? null
                    : splitWholeVariable(template, env, buildVariables, secrets, false);
            if (parts == null) {
                parts = new String[] {expandArgument(template, t -> expand(t, env, buildVariables))};
            }
            if (parts.length == 1 && parts[0] == null) {
                listener.fatalError("The argument %s cannot be passed to msbuild.exe: a variable in it holds a"
                        + " double quote together with ; or , and would add properties of its own", template);
                build.setResult(Result.FAILURE);
                return false;
            }
            for (String arg : parts) {
                if (!arg.isEmpty()) {
                    args.add(arg, showsSecret(template, arg, secrets, values));
                }
            }
        }

        // Build /P:key1=value1;key2=value2 ...
        Map<String, String> propertiesVariables = getPropertiesVariables(build);
        if (buildVariablesAsProperties && !propertiesVariables.isEmpty()) {
            List<String> names = new ArrayList<>();
            List<String> propertyValues = new ArrayList<>();
            BitSet all = new BitSet();
            for (Map.Entry<String, String> entry : propertiesVariables.entrySet()) {
                names.add((names.isEmpty() ? "" : ";") + entry.getKey() + "=");
                propertyValues.add(String.valueOf(entry.getValue()).replaceAll("[\r\n]+", " "));
            }
            all.set(0, names.size());
            String properties = joinProperties("/p:", names, propertyValues, all);
            if (properties == null) {
                listener.fatalError("The build variables cannot be passed to msbuild.exe as properties: one holds a"
                        + " double quote together with ; or , and would add properties of its own");
                build.setResult(Result.FAILURE);
                return false;
            }
            args.add(properties, values.stream().anyMatch(properties::contains));
        }

        // If a msbuild file is specified, then add it as an argument, otherwise
        // msbuild will search for any file that ends in .proj or .sln
        String normalizedFile = null;
        boolean maskFile = false;
        if (msBuildFile != null && !msBuildFile.trim().isEmpty()) {
            String template = msBuildFile.replaceAll("[\t\r\n]+", " ");
            normalizedFile = expand(template, env, buildVariables).trim();
            maskFile = showsSecret(template, normalizedFile, secrets, values);
            // the file was passed through unquoted before, so users may have quoted it themselves
            if (normalizedFile.length() > 1 && normalizedFile.startsWith("\"") && normalizedFile.endsWith("\"")) {
                normalizedFile = normalizedFile.substring(1, normalizedFile.length() - 1);
            }
            if (normalizedFile.isEmpty()) {
                normalizedFile = null;
            } else {
                args.add(normalizedFile, maskFile);
            }
        }

        FilePath pwd = build.getModuleRoot();
        if (normalizedFile != null) {
            FilePath msBuildFilePath = pwd.child(normalizedFile);
            if (!msBuildFilePath.exists()) {
                pwd = build.getWorkspace();
            }
        }

        int unpassable = misreadArgument(args);
        if (unpassable >= 0) {
            listener.fatalError("The argument %s cannot be passed to msbuild.exe: it has a double quote that msbuild.exe"
                    + " would not read as written. Write quotes in pairs, like /p:Name=\\\"a b\\\", and keep a quote in"
                    + " the value of a variable away from ; and ,",
                    args.toMaskArray()[unpassable] ? "******" : args.toList().get(unpassable));
            build.setResult(Result.FAILURE);
            return false;
        }
        int cpi = doNotUseChcpCommand ? 0 : getCodePageIdentifier(build.getCharset());
        args = toWindowsCommand(args, cpi);

        try {
            listener.getLogger()
                    .printf("Executing the command %s from %s%n", args, pwd);
            // Annotate errors/warnings, and count them for the summary
            MSBuildConsoleAnnotator annotator = new MSBuildConsoleAnnotator(listener.getLogger(), build.getCharset());
            MsBuildConsoleParser mbcp = new MsBuildConsoleParser(annotator, build.getCharset());
            // Launch the msbuild.exe
            int r = launcher.launch().cmds(singleArgument(args)).envs(env).stdout(mbcp).pwd(pwd).join();
            // a last line without newline is still buffered; close() would close the build log
            mbcp.forceEol();
            annotator.forceEol();
            // The summary is missing with /clp:NoSummary or a localized MSBuild, so count warning lines too
            if (unstableIfWarnings && (mbcp.getNumberOfWarnings() > 0 || annotator.getNumberOfWarnings() > 0)) {
                listener.getLogger().println("> Set build UNSTABLE because there are warnings.");
                build.setResult(Result.UNSTABLE);
            }
            // Return the result of the compilation
            return continueOnBuildFailure || (r == 0);
        } catch (IOException e) {
            Util.displayIOException(e, listener);
            build.setResult(Result.FAILURE);
            return false;
        }
    }

    /**
     * Wraps the command in {@code cmd.exe /C}, quoting cmd.exe metacharacters and {@code %VAR%} in every argument,
     * so build variable values cannot inject commands. Only the {@code &} after {@code chcp} stays unquoted.
     */
    static ArgumentListBuilder toWindowsCommand(ArgumentListBuilder args, int codePage) {
        if (codePage != 0) {
            args.prepend("chcp", String.valueOf(codePage), "&");
        }
        List<String> original = args.toList();
        ArgumentListBuilder quoted = args.toWindowsCommand(true);
        List<String> list = quoted.toList();
        boolean[] mask = quoted.toMaskArray();
        ArgumentListBuilder result = new ArgumentListBuilder();
        for (int i = 0; i < list.size(); i++) {
            // [cmd.exe, /C, "chcp, <codePage>, "&", ...]
            String arg = codePage != 0 && i == 4 ? "&" : list.get(i);
            int j = i - 2;
            // the first argument, chcp or msbuild.exe, carries the opening quote of the command
            if (j > 0 && j < original.size() && passesAsWritten(original.get(j))) {
                arg = original.get(j);
            } else if (j > 0 && j < original.size() && !arg.startsWith("\"")
                    && original.get(j).chars().anyMatch(c -> isDotNetWhiteSpace((char) c))) {
                // Java quotes only a space, but msbuild.exe also splits at a tab or no-break space
                arg = '"' + arg + '"';
            }
            result.add(doubleBackslashesBeforeClosingQuote(arg), mask[i]);
        }
        return result;
    }

    /**
     * Expands an argument. msbuild.exe splits a property switch like {@code /p:A=1;B=2} at every {@code ;} and
     * {@code ,} outside quotes, so the value of a variable after a {@code =}, like {@code /p:V=${VERSION}}, is put
     * in quotes when it has one: it cannot add properties of its own. A variable that is a whole property, like
     * {@code /p:${PROPERTIES}}, is meant to hold several. Returns {@code null} when a value cannot be passed, or
     * when quotes in the name of the switch leave open how msbuild.exe reads the rest.
     */
    @CheckForNull
    static String expandArgument(String template, UnaryOperator<String> expand) {
        int colon = template.indexOf(':');
        if (colon < 0 || template.indexOf('$') < 0 && template.indexOf('%') < 0) {
            return expand.apply(template);
        }
        String name = template.substring(0, colon + 1);
        if (name.indexOf('"') >= 0 && PROPERTY_SWITCH.matcher(name.replace("\"", "")).matches()) {
            // msbuild.exe drops quotes that open in the name of a switch, so they protect no ; or , after it;
            // a pair around the whole argument means the same as none
            if (!template.endsWith("\"") || template.indexOf('"', 1) != template.length() - 1) {
                return null;
            }
            template = template.substring(1, template.length() - 1);
        }
        Matcher m = PROPERTY_SWITCH.matcher(template);
        if (!m.lookingAt()) {
            return expand.apply(template);
        }
        List<String> names = new ArrayList<>();
        List<String> values = new ArrayList<>();
        BitSet variables = new BitSet();
        boolean quoted = false;
        int start = m.end();
        for (int i = start; i <= template.length(); i++) {
            char c = i < template.length() ? template.charAt(i) : ';';
            if (c == '"') {
                quoted = !quoted;
            } else if (i == template.length() || !quoted && (c == ';' || c == ',')) {
                // the separator stays in front of its piece
                String separator = names.isEmpty() ? "" : template.substring(start - 1, start);
                String piece = template.substring(start, i);
                // the = of %NAME:a=b% is not the one after the property name
                int equals = WINDOWS_VARIABLE.matcher(piece).replaceAll(r -> "%".repeat(r.group().length()))
                        .indexOf('=');
                if (equals < 0) {
                    names.add(separator + expand.apply(piece));
                    values.add("");
                } else {
                    String value = piece.substring(equals + 1);
                    variables.set(names.size(), value.indexOf('$') >= 0 || value.indexOf('%') >= 0);
                    names.add(separator + expand.apply(piece.substring(0, equals + 1)));
                    values.add(expand.apply(value));
                }
                start = i + 1;
            }
        }
        return joinProperties(m.group(), names, values, variables);
    }

    /**
     * Joins the names and values of a property switch. A value from a variable with a {@code ;} or {@code ,} outside
     * quotes, or a quote left open, is put in quotes; with a quote of its own that is not possible and the result is
     * {@code null}. An argument with quotes passes as written, so values with white space then need quotes too.
     */
    @CheckForNull
    static String joinProperties(String prefix, List<String> names, List<String> values, BitSet variables) {
        List<String> result = new ArrayList<>(values);
        boolean added = false;
        for (int i = variables.nextSetBit(0); i >= 0; i = variables.nextSetBit(i + 1)) {
            String value = values.get(i);
            boolean quoted = false;
            boolean separator = false;
            for (int j = 0; j < value.length(); j++) {
                char c = value.charAt(j);
                quoted ^= c == '"';
                separator |= !quoted && (c == ';' || c == ',');
            }
            if (separator || quoted) {
                if (value.indexOf('"') >= 0) {
                    return null;
                }
                result.set(i, '"' + value + '"');
                added = true;
            }
        }
        StringBuilder joined = new StringBuilder(prefix);
        for (int i = 0; i < names.size(); i++) {
            String value = result.get(i);
            boolean space = added && value.indexOf('"') < 0 && value.chars().anyMatch(c -> isDotNetWhiteSpace((char) c));
            joined.append(names.get(i)).append(space ? '"' + value + '"' : value);
        }
        return joined.toString();
    }

    /**
     * Whether an argument with quotes can pass to cmd.exe and msbuild.exe as written: its quotes pair up, with no
     * cmd.exe metacharacter, line break or white space outside them. msbuild.exe parses its own command line
     * (QuotingUtilities.SplitUnquoted) and would take {@code \"} as a literal quote and {@code ""} inside quotes as a
     * literal quote that also ends them, so neither may occur.
     */
    static boolean passesAsWritten(String arg) {
        boolean quoted = false;
        boolean quotes = false;
        for (int i = 0; i < arg.length(); i++) {
            char c = arg.charAt(i);
            if (c == '"') {
                if (i > 0 && arg.charAt(i - 1) == '\\' || quoted && i + 1 < arg.length() && arg.charAt(i + 1) == '"') {
                    return false;
                }
                quoted = !quoted;
                quotes = true;
            } else if ("&|<>^%\r\n".indexOf(c) >= 0 || !quoted && isDotNetWhiteSpace(c)) {
                return false;
            }
        }
        return quotes && !quoted;
    }

    /**
     * The first argument after msbuild.exe that msbuild.exe would not read as it was given, or -1. The command is
     * split like msbuild.exe splits its own command line: each argument has to come back as one piece, unquoted to
     * its text when cmd.exe needed it quoted. Such an argument must not hold a quote together with {@code ;} or
     * {@code ,}, where msbuild.exe splits the parameters of a switch by rules of their own.
     */
    static int misreadArgument(ArgumentListBuilder args) {
        List<String> given = args.toList();
        List<String> written = toWindowsCommand(args.clone(), 0).toList();
        StringBuilder line = new StringBuilder("msbuild.exe");
        for (int i = 1; i < given.size(); i++) {
            // [cmd.exe, /C, "msbuild.exe, argument, ...]
            line.append(' ').append(written.get(i + 2));
        }
        // cmd.exe leaves the space before && in the command line of msbuild.exe
        List<String> pieces = splitUnquoted(line.append(' ').toString());
        for (int i = 1; i < given.size(); i++) {
            String arg = given.get(i);
            boolean asWritten = written.get(i + 2).equals(arg);
            if (i >= pieces.size() || !(asWritten ? pieces.get(i) : unquote(pieces.get(i))).equals(arg)
                    || !asWritten && arg.indexOf('"') >= 0 && (arg.indexOf(';') >= 0 || arg.indexOf(',') >= 0)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * QuotingUtilities.SplitUnquoted of msbuild.exe: splits at white space outside quotes and keeps the quotes.
     * {@code ""} inside quotes is one literal quote that also ends them; a quote after an odd number of backslashes
     * is literal. A quote left open takes the rest of the line into its piece.
     */
    static List<String> splitUnquoted(String line) {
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
                    if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        piece.append('"');
                        i++;
                    }
                    quoted = !quoted;
                }
            } else if (!quoted && isDotNetWhiteSpace(c)) {
                if (piece.length() > 0) {
                    pieces.add(piece.toString());
                    piece.setLength(0);
                }
            } else {
                piece.append(c);
            }
            backslashes = 0;
        }
        if (piece.length() > 0) {
            pieces.add(piece.toString());
        }
        return pieces;
    }

    /** QuotingUtilities.Unquote of msbuild.exe: removes the quotes that open and close, and the escaping backslashes. */
    static String unquote(String piece) {
        StringBuilder text = new StringBuilder();
        boolean quoted = false;
        int backslashes = 0;
        for (int i = 0; i < piece.length(); i++) {
            char c = piece.charAt(i);
            if (c == '\\') {
                backslashes++;
            } else if (c == '"') {
                text.append("\\".repeat(backslashes / 2));
                if (backslashes % 2 == 0) {
                    if (quoted && i + 1 < piece.length() && piece.charAt(i + 1) == '"') {
                        text.append('"');
                        i++;
                    }
                    quoted = !quoted;
                } else {
                    text.append('"');
                }
                backslashes = 0;
            } else {
                text.append("\\".repeat(backslashes)).append(c);
                backslashes = 0;
            }
        }
        return text.append("\\".repeat(backslashes)).toString();
    }

    /** Values of the given secrets, as they can occur in an argument. */
    static Set<String> secretValues(Set<String> secrets, EnvVars env, Map<String, String> buildVariables) {
        Set<String> values = new HashSet<>();
        for (String name : secrets) {
            String value = buildVariables.containsKey(name) ? buildVariables.get(name) : env.get(name);
            if (value != null && !value.isEmpty()) {
                values.add(value);
                values.add(value.replaceAll("[\r\n]+", " "));
            }
        }
        return values;
    }

    /**
     * Whether an argument shows a secret: it names one, or a variable in it brings one along, like
     * {@code ARGS=/p:T=${SECRET}}. Text written in the field is not compared, so a short secret like {@code 1}
     * does not mask {@code /m:1}.
     */
    static boolean showsSecret(String template, String arg, Set<String> secrets, Set<String> values) {
        return referencesAny(template, secrets)
                || (template.indexOf('$') >= 0 || template.indexOf('%') >= 0) && values.stream().anyMatch(arg::contains);
    }

    /** {@code char.IsWhiteSpace} of .NET, where msbuild.exe splits its command line. */
    static boolean isDotNetWhiteSpace(char c) {
        int type = Character.getType(c);
        return type == Character.SPACE_SEPARATOR || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR || c >= '\t' && c <= '\r' || c == '\u0085';
    }

    /**
     * {@code "C:\a b\"} would end with an escaped quote for msbuild.exe; backslashes before a closing quote
     * have to be doubled (MSVC command line rules).
     */
    static String doubleBackslashesBeforeClosingQuote(String arg) {
        if (arg.length() < 3 || !arg.endsWith("\\\"")) {
            return arg;
        }
        int end = arg.length() - 1;
        int start = end;
        while (start > 0 && arg.charAt(start - 1) == '\\') {
            start--;
        }
        return arg.substring(0, end) + arg.substring(start, end) + "\"";
    }

    /**
     * Passes everything after {@code /C} as one argument. As a separate argument, Java quotes a quoted argument
     * ending in {@code \"} again, which breaks it.
     */
    static ArgumentListBuilder singleArgument(ArgumentListBuilder windowsCommand) {
        List<String> list = windowsCommand.toList();
        boolean masked = false;
        for (boolean m : windowsCommand.toMaskArray()) {
            masked |= m;
        }
        return new ArgumentListBuilder(list.get(0), list.get(1))
                .add(String.join(" ", list.subList(2, list.size())), masked);
    }

    /**
     * Whether {@code template} uses one of {@code names} as {@code $NAME}, {@code ${NAME}} or {@code %NAME%}. Masking
     * by the template instead of by the value keeps a short secret like "1" from masking every argument containing a 1.
     */
    static boolean referencesAny(String template, Set<String> names) {
        boolean[] found = {false};
        // which % pairs up depends on which names exist, so try every % as the start of a variable
        Matcher m = WINDOWS_VARIABLE.matcher(template);
        for (int i = template.indexOf('%'); i >= 0 && !found[0]; i = template.indexOf('%', i + 1)) {
            if (m.region(i, template.length()).lookingAt()) {
                String name = m.group(1);
                // cmd.exe names are case-insensitive, %secret% expands a SECRET too
                // ponytail: %${X}% names a variable only known at build time, so any secret masks it
                found[0] = names.stream().anyMatch(name::equalsIgnoreCase) || name.contains("$") && !names.isEmpty();
            }
        }
        Util.replaceMacro(template, name -> {
            // EnvVars expands ${secret} to SECRET too
            found[0] |= names.stream().anyMatch(name::equalsIgnoreCase);
            return null;
        });
        return found[0];
    }

    private Map<String, String> getPropertiesVariables(AbstractBuild<?, ?> build) {

        Map<String, String> buildVariables = build.getBuildVariables();

        final Set<String> sensitiveBuildVariables = build.getSensitiveBuildVariables();
        if (sensitiveBuildVariables.isEmpty()) {
            return buildVariables;
        }

        for (String sensitiveBuildVariable : sensitiveBuildVariables) {
            buildVariables.remove(sensitiveBuildVariable);
        }

        return buildVariables;
    }

    /**
     * Get the full path of the tool to run.
     * If given path is a directory, this will append the executable name.
     */
    static String getToolFullPath(Launcher launcher, String pathToTool, String execName)
            throws IOException, InterruptedException {
        String fullPathToMsBuild = (pathToTool != null ? pathToTool : "");

        FilePath exec = new FilePath(launcher.getChannel(), fullPathToMsBuild);
        if (exec.isDirectory()) {
            if (!fullPathToMsBuild.endsWith("\\")) {
                fullPathToMsBuild = fullPathToMsBuild + "\\";
            }

            fullPathToMsBuild = fullPathToMsBuild + execName;
        }

        return fullPathToMsBuild;
    }

    @Override
    public Descriptor<Builder> getDescriptor() {
        return super.getDescriptor();
    }

    /**
     * Splits on whitespace outside double quotes and removes the quotes, like the Windows command line.
     * Backslashes are literal, so paths like {@code bin\} or {@code \\server\share} keep them, except before a
     * quote: {@code \"} is a literal quote and {@code \\"} a backslash followed by a quote that opens or closes.
     * A pair of {@code \"} keeps the text between them together, like a pair of quotes.
     */
    @NonNull
    static String[] tokenizeArgs(String args) {
        return tokenizeArgs(args, new BitSet());
    }

    /**
     * Like {@link #tokenizeArgs(String)}, setting in {@code quotedTokens} the index of every token that had a quote
     * that opens or closes; an escaped {@code \"} does not count.
     */
    @NonNull
    static String[] tokenizeArgs(String args, BitSet quotedTokens) {
        List<String> tokens = new ArrayList<>();
        if (args == null) {
            return new String[0];
        }
        StringBuilder token = new StringBuilder();
        boolean quoted = false;
        boolean inToken = false;
        // between a pair of \" white space does not separate, as when cmd.exe and msbuild.exe read them before 1.45
        boolean literal = false;
        for (int i = 0; i < args.length(); i++) {
            char c = args.charAt(i);
            if (c == '\\') {
                int end = i;
                while (end < args.length() && args.charAt(end) == '\\') {
                    end++;
                }
                int backslashes = end - i;
                boolean beforeQuote = end < args.length() && args.charAt(end) == '"';
                token.append("\\".repeat(beforeQuote ? backslashes / 2 : backslashes));
                if (beforeQuote && backslashes % 2 != 0) {
                    token.append('"');
                    literal = !literal;
                    end++;
                }
                inToken = true;
                // the loop's i++ moves to the quote that opens or closes, or past the run
                i = end - 1;
            } else if (c == '"') {
                quoted = !quoted;
                inToken = true;
                quotedTokens.set(tokens.size());
            } else if (Character.isWhitespace(c) && !quoted && !literal) {
                if (inToken) {
                    tokens.add(token.toString());
                    token.setLength(0);
                    inToken = false;
                }
            } else {
                token.append(c);
                inToken = true;
            }
        }
        if (inToken) {
            tokens.add(token.toString());
        }
        return tokens.toArray(new String[0]);
    }

    /**
     * Splits the value of an unquoted argument that is only a variable, such as {@code ${MSBUILD_ARGS}}, into
     * several arguments, as before 1.45 but only for a whole argument: whoever sets it could pass a whole switch
     * anyway. Returns {@code null} when the argument has to stay one: it is not a whole variable, the variable is
     * unknown or a secret, or a build variable value inside it, like {@code /p:V=${VERSION}}, would change where
     * the arguments start or end.
     */
    @CheckForNull
    @SuppressFBWarnings(value = "PZLA_PREFER_ZERO_LENGTH_ARRAYS",
            justification = "null keeps one argument, an empty array is an empty value")
    static String[] splitWholeVariable(String template, EnvVars env, Map<String, String> buildVariables,
            Set<String> secrets, boolean windowsOnly) {
        Matcher m = WHOLE_VARIABLE.matcher(template);
        if (!m.matches() || windowsOnly && m.group(3) == null) {
            return null;
        }
        String value;
        String name;
        if (m.group(3) != null) {
            // ${NAME} was expanded before cmd.exe saw %${NAME}%, but never in default args; cmd.exe does not expand
            // a value again
            name = windowsOnly ? m.group(3) : expandMacros(m.group(3), env, buildVariables);
            value = env.get(name);
        } else {
            name = m.group(1) != null ? m.group(1) : m.group(2);
            value = resolve(name, env, buildVariables);
        }
        // a secret split into words would show their number in the log and escape filters looking for its value
        if (value == null || secrets.stream().anyMatch(name::equalsIgnoreCase)) {
            return null;
        }
        // cmd.exe would end the command at a line break; a tab stays inside quotes
        String flat = value.replaceAll("[\r\n]+", " ");
        String[] parts = tokenizeArgs(flat);
        // every build variable value inside it is replaced by a plain word: the split has to stay the same
        List<String> inners = new ArrayList<>();
        for (Map.Entry<String, String> variable : buildVariables.entrySet()) {
            String inner = variable.getValue();
            String flatInner = inner == null ? "" : inner.replaceAll("[\r\n]+", " ");
            if (flatInner.equals(flat)) {
                if (name.equalsIgnoreCase(variable.getKey())) {
                    // the parameter itself
                    return parts;
                }
                // all of another parameter, like MSBUILD_ARGS=${ARGS}, splits like ${ARGS} itself; the equal value
                // says nothing about the others, a second parameter could hold a copy of the whole value
                continue;
            }
            if (!flatInner.isEmpty() && flat.contains(flatInner)) {
                inners.add(flatInner);
            }
        }
        if (inners.isEmpty()) {
            return parts;
        }
        // the placeholders are private use characters, of which there are 6400
        if (flat.indexOf(PLACEHOLDER) >= 0 || inners.size() > 6000) {
            return null;
        }
        // ponytail: compares every build variable value with the whole value, slow only with thousands of them
        inners.sort(Comparator.comparingInt(String::length).reversed());
        String plain = flat;
        for (int i = 0; i < inners.size(); i++) {
            plain = plain.replace(inners.get(i), placeholder(i));
        }
        String[] same = tokenizeArgs(plain);
        for (int j = 0; j < same.length; j++) {
            for (int i = 0; i < inners.size(); i++) {
                same[j] = same[j].replace(placeholder(i), inners.get(i));
            }
        }
        return Arrays.equals(parts, same) ? parts : null;
    }

    private static final char PLACEHOLDER = '\u0001';

    private static String placeholder(int i) {
        return PLACEHOLDER + String.valueOf((char) ('\uE000' + i)) + PLACEHOLDER;
    }

    /**
     * The value of {@code ${NAME}}: an environment variable, whose own {@code ${NAME}} can still name a build
     * variable, as 1.44 expanded the environment and then the build variables; otherwise a build variable.
     */
    @CheckForNull
    private static String resolve(String name, EnvVars env, Map<String, String> buildVariables) {
        String value = env.get(name);
        return value != null ? Util.replaceMacro(value, buildVariables) : buildVariables.get(name);
    }

    /** Expands {@code ${NAME}} and {@code $NAME} in one pass, so {@code $$} stands for one {@code $}. */
    private static String expandMacros(String text, EnvVars env, Map<String, String> buildVariables) {
        return Util.replaceMacro(text, name -> resolve(name, env, buildVariables));
    }

    /**
     * Expands environment and build variables; a line break would end the cmd.exe command line. Values are not
     * expanded again: {@code %} in a {@code ${NAME}} value and {@code $} in a {@code %NAME%} value stay as they are.
     */
    private static String expand(String template, EnvVars env, Map<String, String> buildVariables) {
        String expanded = expandWindowsVariables(template, env, text -> expandMacros(text, env, buildVariables));
        return expanded.replaceAll("[\r\n]+", " ");
    }

    /**
     * Expands {@code %NAME%}, {@code %NAME:~start,length%} and {@code %NAME:find=replace%} like cmd.exe, which
     * cannot do it itself because the command quotes {@code %}. Unknown names stay as cmd.exe leaves them. The text
     * around the variables and {@code ${NAME}} inside them, but not their values, goes through {@code text}.
     */
    static String expandWindowsVariables(String template, EnvVars env, UnaryOperator<String> text) {
        StringBuilder result = new StringBuilder();
        Matcher m = WINDOWS_VARIABLE.matcher(template);
        int literal = 0;
        int from = 0;
        while (m.find(from)) {
            // ${NAME} was expanded before cmd.exe saw %${NAME}%
            String value = env.get(expandName(m.group(1), text));
            String edited = value == null ? null : editWindowsVariable(value, expandName(m.group(2), text));
            if (edited == null) {
                // cmd.exe keeps %NAME and starts the next variable at the closing %
                from = m.end() - 1;
            } else {
                result.append(text.apply(template.substring(literal, m.start()))).append(edited);
                literal = from = m.end();
            }
        }
        return result.append(text.apply(template.substring(literal))).toString();
    }

    private static String expandName(String name, UnaryOperator<String> text) {
        return name == null || !name.contains("$") ? name : text.apply(name);
    }

    /** Applies the part after {@code :}, or returns null if cmd.exe would not understand it. */
    private static String editWindowsVariable(String value, String modifier) {
        if (modifier == null) {
            return value;
        }
        Matcher substring = SUBSTRING.matcher(modifier);
        if (substring.matches()) {
            int length = value.length();
            int offset = Integer.parseInt(substring.group(1));
            int start = offset < 0 ? Math.max(0, length + offset) : Math.min(offset, length);
            int end = length;
            if (substring.group(2) != null) {
                int count = Integer.parseInt(substring.group(2));
                // a negative length leaves out that many characters at the end
                end = count < 0 ? length + count : (int) Math.min(length, (long) start + count);
            }
            return end <= start ? "" : value.substring(start, end);
        }
        int equals = modifier.indexOf('=');
        if (equals < 1) {
            return null;
        }
        String find = modifier.substring(0, equals);
        String replace = modifier.substring(equals + 1);
        if (find.startsWith("*")) {
            // *find replaces everything up to and including the first match
            Matcher first = ignoringCase(find.substring(1)).matcher(value);
            return find.length() == 1 || !first.find() ? value : replace + value.substring(first.end());
        }
        return ignoringCase(find).matcher(value).replaceAll(Matcher.quoteReplacement(replace));
    }

    private static Pattern ignoringCase(String literal) {
        return Pattern.compile(Pattern.quote(literal), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    @Extension
    @Symbol("msbuild")
    @SuppressFBWarnings(value = "VO_VOLATILE_REFERENCE_TO_ARRAY", justification = "untriaged")
    public static final class DescriptorImpl extends BuildStepDescriptor<Builder> {
        @CopyOnWrite
        private volatile MsBuildInstallation[] installations = new MsBuildInstallation[0];

        public DescriptorImpl() {
            super(MsBuildBuilder.class);
            load();
        }

        @Override
        public String getDisplayName() {
            return Messages.MsBuildBuilder_DisplayName();
        }

        @Override
        public boolean isApplicable(Class<? extends AbstractProject> aClass) {
            return true;
        }

        public MsBuildInstallation[] getInstallations() {
            return Arrays.copyOf(installations, installations.length);
        }

        public void setInstallations(MsBuildInstallation... antInstallations) {
            this.installations = antInstallations;
            save();
        }

        public MsBuildInstallation.DescriptorImpl getToolDescriptor() {
            return ToolInstallation.all().get(MsBuildInstallation.DescriptorImpl.class);
        }
    }

    /**
     * Get the code page identifier for the given charset.
     *
     * @param charset the charset
     * @return the code page identifier
     */
    public static int getCodePageIdentifier(Charset charset) {
        Integer code = CHARSET_CODE_MAP.get(charset.name().toUpperCase(Locale.ENGLISH));
        return code != null ? code : 0;
    }
}
