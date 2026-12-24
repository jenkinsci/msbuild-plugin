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

import hudson.console.LineTransformationOutputStream;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parser to find the number of Warnings/Errors of MsBuild compilation
 *
 * @author Damien Finck
 */
public class MsBuildConsoleParser extends LineTransformationOutputStream {
    // a number starts where no digit precedes it; trying every digit of a 20,000 digit line took seconds
    private static final Pattern WARNINGS = Pattern.compile("(?<!\\d)(\\d+)\\sWarning\\(s\\)");
    private static final Pattern ERRORS = Pattern.compile("(?<!\\d)(\\d+)\\sError\\(s\\)");

    private final OutputStream out;
    private final Charset charset;

    private int numberOfWarnings = -1;
    private int numberOfErrors = -1;

    public MsBuildConsoleParser(OutputStream out, Charset charset) {
        this.out = out;
        this.charset = charset;
    }

    public int getNumberOfWarnings() {
        return numberOfWarnings;
    }

    public int getNumberOfErrors() {
        return numberOfErrors;
    }

    @Override
    protected void eol(byte[] b, int len) throws IOException {
        String line = charset.decode(ByteBuffer.wrap(b, 0, len)).toString();

        // trim off CR/LF from the end
        line = trimEOL(line);

        Matcher mWarnings = WARNINGS.matcher(line);
        Matcher mErrors = ERRORS.matcher(line);

        if (mWarnings.find()) { // Match the number of warnings
            numberOfWarnings = parseCount(mWarnings.group(1), numberOfWarnings);
        } else if (mErrors.find()) { // Match the number of errors
            numberOfErrors = parseCount(mErrors.group(1), numberOfErrors);
        }

        // Write to output
        out.write(b, 0, len);
    }

    private static int parseCount(String digits, int fallback) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) { // more digits than an int holds
            return fallback;
        }
    }

    @Override
    public void close() throws IOException {
        super.close();
        out.close();
    }
}
