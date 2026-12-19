package org.hongxi.babi.spring.tool;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Tool for searching code in a directory using pattern matching.
 *
 * <p>Uses ripgrep ({@code rg}) if available, falls back to {@code grep -rn}.
 * Spring AI counterpart of AgentScope HarnessAgent's built-in grep tool.
 */
public class CodeSearchTool {

    /** Default maximum number of results. */
    private static final int DEFAULT_MAX_RESULTS = 50;

    /** Timeout for the search process in seconds. */
    private static final int SEARCH_TIMEOUT_SECONDS = 15;

    @Tool(name = "code_search", description = "Search for a pattern in files under a directory. Returns matching lines "
            + "with file paths and line numbers. Uses ripgrep if available, falls back to grep. "
            + "Supports regex patterns.")
    public String codeSearch(
            @ToolParam(description = "The text or regex pattern to search for") String pattern,
            @ToolParam(description = "Directory to search in (default: current directory)") String directory,
            @ToolParam(description = "Optional glob to filter files, e.g. '*.java', '*.py'", required = false) String filePattern,
            @ToolParam(description = "Maximum number of results to return (default: 50)") int maxResults) {
        if (pattern == null || pattern.isBlank()) {
            return "Error: pattern cannot be empty";
        }
        if (directory == null || directory.isBlank()) {
            directory = ".";
        }
        if (maxResults <= 0) {
            maxResults = DEFAULT_MAX_RESULTS;
        }

        try {
            if (isRipgrepAvailable()) {
                return searchWithRipgrep(pattern, directory, filePattern, maxResults);
            } else {
                return searchWithGrep(pattern, directory, filePattern, maxResults);
            }
        } catch (Exception e) {
            return "Error searching: " + e.getMessage();
        }
    }

    private static boolean isRipgrepAvailable() {
        try {
            Process p = new ProcessBuilder("which", "rg").redirectErrorStream(true).start();
            p.waitFor(3, TimeUnit.SECONDS);
            return p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static String searchWithRipgrep(String pattern, String directory,
                                            String filePattern, int maxResults) throws Exception {
        var cmd = new ArrayList<String>();
        cmd.add("rg");
        cmd.add("--no-heading");
        cmd.add("--line-number");
        cmd.add("--max-count");
        cmd.add(String.valueOf(maxResults));
        if (filePattern != null && !filePattern.isBlank()) {
            cmd.add("--glob");
            cmd.add(filePattern);
        }
        cmd.add(pattern);
        cmd.add(directory);
        return executeSearch(cmd, pattern, maxResults);
    }

    private static String searchWithGrep(String pattern, String directory,
                                         String filePattern, int maxResults) throws Exception {
        var cmd = new ArrayList<String>();
        cmd.add("grep");
        cmd.add("-rn");
        cmd.add("--max-count");
        cmd.add(String.valueOf(maxResults));
        if (filePattern != null && !filePattern.isBlank()) {
            cmd.add("--include");
            cmd.add(filePattern);
        }
        cmd.add(pattern);
        cmd.add(directory);
        return executeSearch(cmd, pattern, maxResults);
    }

    private static String executeSearch(ArrayList<String> cmd, String pattern, int maxResults) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process process = pb.start();

        StringBuilder output = new StringBuilder();
        int lineCount = 0;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null && lineCount < maxResults) {
                output.append(line).append("\n");
                lineCount++;
            }
        }

        boolean finished = process.waitFor(SEARCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }

        if (output.isEmpty()) {
            return "No matches found for pattern: " + pattern;
        }

        String result = output.toString();
        if (lineCount >= maxResults) {
            result += "\n[Showing first " + maxResults
                    + " results. Narrow your pattern or increase max_results for more.]";
        }
        return result;
    }
}
