package hudson.plugins.msbuild;

import hudson.Extension;
import hudson.MarkupText;
import hudson.console.ConsoleAnnotationDescriptor;
import hudson.console.ConsoleAnnotator;
import hudson.console.ConsoleNote;
import org.jenkinsci.Symbol;

import java.io.Serial;
import java.util.regex.Pattern;

/**
 * Annotation for MSBuild and CSC error messages
 */
public class MSBuildErrorNote extends ConsoleNote<Object> {
    /** Pattern to identify error messages */

    @Serial
    private static final long serialVersionUID = 1L;

    // "error" starts the line or follows ": " (canonical MSBuild format), optionally as "fatal error" (cl.exe);
    // the leading white space is possessive, a line of 20,000 spaces took seconds to backtrack
    public final static Pattern PATTERN = Pattern.compile("\\s*+(.*:\\s+)?(?:fatal\\s+)?[Ee]rror\\s+(([A-Z]*)\\d+)?:\\s(.*)");

    public MSBuildErrorNote() {
    }

    @Override
    public ConsoleAnnotator<Object> annotate(Object context, MarkupText text, int charPos) {
        text.addMarkup(0, text.length(), "<span class=error-inline>", "</span>");
        return null;
    }

    @Extension @Symbol("msbuildError")
    public static final class DescriptorImpl extends ConsoleAnnotationDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.MsBuildBuilder_ErrorNoteDescription();
        }
    }
}
