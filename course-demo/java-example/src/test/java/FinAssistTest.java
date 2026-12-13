import finassist.agent.FinancialCoachAgent;
import finassist.exception.ValidationException;
import finassist.facade.FinAssistFacade;
import finassist.llm.MockLLMService;
import finassist.model.Expense;
import finassist.model.Income;
import finassist.model.MonthlySummary;
import finassist.repository.FinancialRepository;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class FinAssistTest {
    private static final LocalDate DATE = LocalDate.of(2026, 4, 12);

    @Test
    void coachAsksForClarificationWithoutCallingModelForVagueInput() {
        FinancialRepository repository = new FinancialRepository();
        List<String> prompts = new ArrayList<>();
        FinancialCoachAgent coach = new FinancialCoachAgent(repository, prompt -> {
            prompts.add(prompt);
            return "An answer";
        });

        assertTrue(coach.process("Help").contains("tell me a little more"));
        assertTrue(prompts.isEmpty());
    }

    @Test
    void savedTransactionsRefreshDashboardAndSurviveRepositoryReload(@TempDir Path temp) {
        Path data = temp.resolve("records.ser");
        FinancialRepository repository = new FinancialRepository(data);
        FinAssistFacade facade = new FinAssistFacade(repository, new MockLLMService(), null);
        facade.logIncome(new Income(1000, DATE, "Pay", "Employer", "Salary"));
        assertEquals(0, facade.getDashboard(4, 2026).getTotalExpenses(), 0.001);

        facade.logExpense(new Expense(25, DATE, "Lunch", "Food", "Cafe"));
        assertThrows(ValidationException.class,
            () -> facade.logExpense(new Expense(-1, DATE, "Invalid", "Food", "Cafe")));
        assertEquals(25, facade.getDashboard(4, 2026).getTotalExpenses(), 0.001);

        FinancialRepository reopened = new FinancialRepository(data);
        FinAssistFacade freshFacade = new FinAssistFacade(reopened, new MockLLMService(), null);
        MonthlySummary summary = freshFacade.getDashboard(4, 2026);
        assertEquals(1000, summary.getTotalIncome(), 0.001);
        assertEquals(25, summary.getTotalExpenses(), 0.001);
        assertEquals(2, reopened.getEntries().size());
    }

    @Test
    void monthlySummaryKeepsCalculatedFiguresWhenModelFails() {
        MockLLMService llm = new MockLLMService();
        FinAssistFacade facade = new FinAssistFacade(new FinancialRepository(), llm, null);
        facade.logExpense(new Expense(25, DATE, "Lunch", "Food", "Cafe"));
        llm.setAvailable(false);

        MonthlySummary summary = facade.getMonthlySummary(4, 2026);
        assertEquals(25, summary.getTotalExpenses(), 0.001);
        assertNull(summary.getInterpretation());
        assertTrue(summary.getAiNotice().contains("unavailable"));
    }
}
