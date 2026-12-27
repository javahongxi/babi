package org.hongxi.babi.spring.tool;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tool for reading file contents.
 *
 * <p>Spring AI counterpart of AgentScope HarnessAgent's built-in read tool —
 * Spring AI has no built-in filesystem tools, so it is implemented here.
 */
public class FileReadTool {

    @Tool(name = "read_file", description = "Read the contents of a file at the given path. Returns the file content as a string.")
    public String readFile(
            @ToolParam(description = "Absolute or relative path to the file to read") String filePath) {
        try {
            Path path = Path.of(filePath);
            if (!Files.exists(path)) {
                return "Error: File not found: " + filePath;
            }
            if (!Files.isRegularFile(path)) {
                return "Error: Not a regular file: " + filePath;
            }
            return Files.readString(path);
        } catch (IOException e) {
            return "Error reading file: " + e.getMessage();
        }
    }
}
