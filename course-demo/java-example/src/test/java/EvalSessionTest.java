import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class EvalSessionTest {
    @TempDir Path temp;

    @Test
    void sessionRespondsOncePerInputAndKeepsHistoryUntilEof() throws Exception {
        String firstQuestion = "What did I spend at cafés?";
        String followUp = "What did I ask before?";
        Result session = run("case", List.of(request("first", firstQuestion), request("next", followUp)));

        assertEquals(0, session.exitCode(), session.stderr());
        assertEquals(2, session.responses().size());
        JSONObject first = new JSONObject(session.responses().get(0));
        JSONObject next = new JSONObject(session.responses().get(1));
        assertEquals("first", first.getString("id"));
        assertEquals("next", next.getString("id"));
        assertFalse(first.getBoolean("telemetry_export_ok"));
        assertFalse(next.getBoolean("telemetry_export_ok"));
        assertTrue(first.getString("output").contains(firstQuestion));
        assertTrue(next.getString("output").contains(firstQuestion));

        Result fresh = run("fresh", List.of(request("fresh", followUp)));
        assertEquals(0, fresh.exitCode(), fresh.stderr());
        assertEquals(1, fresh.responses().size());
        assertFalse(new JSONObject(fresh.responses().get(0)).getString("output").contains(firstQuestion));
    }

    @Test
    void invalidRequestExitsWithoutWritingAResponse() throws Exception {
        Result result = run("invalid", List.of("{\"id\":\"first\"}"));
        assertNotEquals(0, result.exitCode());
        assertTrue(result.responses().isEmpty());
        assertTrue(result.stderr().contains("FinAssist evaluation failed"));
    }

    @Test
    @EnabledIfSystemProperty(named = "finassist.test.openai", matches = "true")
    void liveOpenAiAnswersFromRecordsAndUsesCaseHistory() throws Exception {
        String key = System.getenv("OPENAI_API_KEY");
        assertTrue(key != null && !key.isBlank(), "Set OPENAI_API_KEY for the live test");

        Result live = run("openai", List.of(
            request("food", "What is the total of the five Food-category expenses?"),
            request("follow-up", "Repeat the total from your previous answer.")
        ), false);
        assertEquals(0, live.exitCode(), live.stderr());
        assertEquals(2, live.responses().size());
        assertFoodTotal(live.responses().get(0), "food");
        assertFoodTotal(live.responses().get(1), "follow-up");
    }

    private static void assertFoodTotal(String line, String id) {
        JSONObject response = new JSONObject(line);
        assertEquals(id, response.getString("id"));
        String output = response.getString("output");
        assertTrue(output.matches("(?s).*\\b65(?:\\.00)?\\b.*"), output);
    }

    private static String request(String id, String input) {
        return new JSONObject().put("id", id).put("input", input)
            .put("otlp", new JSONObject()).toString();
    }

    private Result run(String label, List<String> input) throws Exception {
        return run(label, input, true);
    }

    private Result run(String label, List<String> input, boolean mock) throws Exception {
        Path stdin = Files.write(temp.resolve(label + ".in"), input);
        Path stdout = temp.resolve(label + ".out");
        Path stderr = temp.resolve(label + ".err");
        ProcessBuilder builder = new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
            "EvalMain", "--eval-session");
        builder.environment().remove("FINASSIST_EVAL_MOCK");
        if (mock) {
            builder.environment().remove("OPENAI_API_KEY");
            builder.environment().put("FINASSIST_EVAL_MOCK", "1");
        }
        Process process = builder.redirectInput(stdin.toFile()).redirectOutput(stdout.toFile())
            .redirectError(stderr.toFile()).start();
        try {
            assertTrue(process.waitFor(mock ? 15 : 150, TimeUnit.SECONDS), "Evaluation process did not exit after EOF");
            return new Result(process.exitValue(), Files.readAllLines(stdout), Files.readString(stderr));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private record Result(int exitCode, List<String> responses, String stderr) {}
}
