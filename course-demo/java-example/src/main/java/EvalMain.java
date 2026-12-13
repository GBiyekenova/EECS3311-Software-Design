import finassist.Main;
import finassist.exception.LLMUnavailableException;
import finassist.facade.FinAssistFacade;
import finassist.llm.LLMService;
import finassist.llm.MockLLMService;
import finassist.llm.OpenAILLMService;
import finassist.repository.FinancialRepository;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** One application session per Case; one JSON line per Input and response. */
public final class EvalMain {
    public static void main(String[] args) {
        if (args.length != 1 || !args[0].equals("--eval-session")) {
            System.err.println("Usage: java -jar my-agent.jar --eval-session");
            System.exit(2);
        }
        boolean mock = "1".equals(System.getenv("FINASSIST_EVAL_MOCK"));
        String key = System.getenv("OPENAI_API_KEY");
        if (!mock && (key == null || key.isBlank())) {
            System.err.println("FinAssist evaluation requires OPENAI_API_KEY.");
            System.exit(2);
        }

        try {
            LLMService llm = mock ? new MockLLMService() : new OpenAILLMService(key);
            FinAssistFacade agent = new FinAssistFacade(new FinancialRepository(), llm, key);
            Main.seed(agent);
            BufferedReader in = new BufferedReader(new InputStreamReader(
                System.in, StandardCharsets.UTF_8));
            PrintWriter out = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
            String line;
            while ((line = in.readLine()) != null) {
                JSONObject request = new JSONObject(line);
                String id = request.getString("id");
                String answer = agent.askCoach(request.getString("input"));
                out.println(new JSONObject().put("id", id)
                    .put("output", answer).put("telemetry_export_ok", false));
                if (out.checkError()) {
                    throw new IllegalStateException("Response pipe closed");
                }
            }
        } catch (LLMUnavailableException error) {
            System.err.println("FinAssist model call failed: " + error.getMessage());
            System.exit(1);
        } catch (Exception error) {
            System.err.println("FinAssist evaluation failed (" + error.getClass().getSimpleName() + ").");
            System.exit(1);
        }
    }
}
