package org.hongxi.babi.spring.tool;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tool for editing files via exact string replacement.
 *
 * <p>Spring AI counterpart of AgentScope HarnessAgent's built-in edit tool.
 */
public class FileEditTool {

    @Tool(name = "edit_file", description = "Edit a file by replacing an exact text match. The old_text must match "
            + "the file content exactly (including whitespace). Only the first occurrence is replaced.",
            requiresConfirmation = true)
    public String editFile(
            @ToolParam(description = "Path to the file to edit") String filePath,
            @ToolParam(description = "The exact text to find in the file (must match precisely)") String oldText,
            @ToolParam(description = "The text to replace it with") String newText) {
        try {
            Path path = Path.of(filePath);
            if (!Files.exists(path)) {
                return "Error: File not found: " + filePath;
            }
            if (!Files.isRegularFile(path)) {
                return "Error: Not a regular file: " + filePath;
            }

            String content = Files.readString(path);
            if (!content.contains(oldText)) {
                return "Error: old_text not found in file. Make sure the text matches exactly, "
                        + "including whitespace and indentation. Try reading the file first to get the exact content.";
            }

            String updated = content.replaceFirst(
                    Pattern.quote(oldText),
                    Matcher.quoteReplacement(newText));

            Files.writeString(path, updated);

            long occurrences = content.split(Pattern.quote(oldText), -1).length - 1;
            if (occurrences > 1) {
                return "Successfully replaced 1 occurrence. Note: " + (occurrences - 1)
                        + " more occurrence(s) of old_text remain in the file.";
            }
            return "Successfully edited " + filePath;
        } catch (IOException e) {
            return "Error editing file: " + e.getMessage();
        }
    }
}
