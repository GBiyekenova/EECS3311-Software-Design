import finassist.exception.ValidationException;
import finassist.facade.FinAssistFacade;
import finassist.llm.MockLLMService;
import finassist.model.Expense;
import finassist.model.Income;
import finassist.model.MonthlySummary;
import finassist.model.Subscription;
import finassist.repository.FinancialRepository;
import finassist.service.FinancialService;
import finassist.service.SubscriptionService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FinancialRecordsTest {
    private static final LocalDate APRIL = LocalDate.of(2026, 4, 1);
    private static final double TOLERANCE = 0.000001;

    @ParameterizedTest
    @ValueSource(doubles = {-1.0, 0.0, Double.NaN})
    void rejectsInvalidAmountsWithoutStoringEitherTransaction(double amount) {
        FinancialRepository repository = new FinancialRepository();
        FinancialService service = new FinancialService(repository);

        assertThrows(ValidationException.class,
            () -> service.addExpense(new Expense(amount, APRIL, "Lunch", "Food", "Cafe")));
        assertThrows(ValidationException.class,
            () -> service.addIncome(new Income(amount, APRIL, "Pay", "Employer", "Salary")));
        assertTrue(repository.getEntries().isEmpty());
    }

    @Test
    void rejectsMissingTransactionArgumentsWithoutStoringRecords() {
        FinancialRepository repository = new FinancialRepository();
        FinancialService service = new FinancialService(repository);

        assertThrows(ValidationException.class,
            () -> service.addExpense(new Expense(1, null, "Lunch", "Food", "Cafe")));
        assertThrows(ValidationException.class,
            () -> service.addExpense(new Expense(1, APRIL, "Lunch", " ", "Cafe")));
        assertThrows(ValidationException.class,
            () -> service.addExpense(new Expense(1, APRIL, "Lunch", "Food", null)));
        assertThrows(ValidationException.class,
            () -> service.addIncome(new Income(1, APRIL, "Pay", " ", "Salary")));
        assertTrue(repository.getEntries().isEmpty());
    }

    @Test
    void dashboardCalculatesCategoryTotalsWithinMonthAndYearBoundaries() {
        FinAssistFacade facade = new FinAssistFacade(
            new FinancialRepository(), new MockLLMService(), null);
        facade.logIncome(new Income(1000, APRIL, "Pay", "Employer", "Salary"));
        facade.logExpense(new Expense(0.01, APRIL, "Lunch", "Food", "Cafe"));
        facade.logExpense(new Expense(19.99, APRIL.plusDays(29), "Lunch", "Food", "Cafe"));
        facade.logExpense(new Expense(30, APRIL, "Groceries", "Groceries", "Market"));
        facade.logExpense(new Expense(200, APRIL.minusDays(1), "March", "Food", "Cafe"));
        facade.logExpense(new Expense(300, APRIL.plusMonths(1), "May", "Food", "Cafe"));
        facade.logExpense(new Expense(400, APRIL.minusYears(1), "Last year", "Food", "Cafe"));

        MonthlySummary summary = facade.getDashboard(4, 2026);

        assertEquals(4, summary.getEntryCount());
        assertEquals(Map.of("Food", 20.0, "Groceries", 30.0), summary.getCategoryTotals());
        assertEquals(50, summary.getTotalExpenses(), TOLERANCE);
        assertEquals(950, summary.getProfit(), TOLERANCE);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 13})
    void rejectsMonthsOutsideCalendarRange(int month) {
        FinAssistFacade facade = new FinAssistFacade(
            new FinancialRepository(), new MockLLMService(), null);
        assertThrows(ValidationException.class, () -> facade.getDashboard(month, 2026));
    }

    @Test
    void subscriptionTotalsAndRemovalPersistAcrossRepositoryReloads(@TempDir Path temp) {
        Path file = temp.resolve("records.ser");
        SubscriptionService subscriptions = new SubscriptionService(new FinancialRepository(file));
        Subscription weekly = new Subscription("Weekly", 3, "weekly", APRIL);
        subscriptions.addSubscription(weekly);
        subscriptions.addSubscription(new Subscription("Monthly", 10, "MONTHLY", APRIL));
        subscriptions.addSubscription(new Subscription("Yearly", 120, "YEARLY", APRIL));

        SubscriptionService reopened = new SubscriptionService(new FinancialRepository(file));
        assertEquals(33, reopened.calculateMonthlyCost(), TOLERANCE);
        assertEquals(3, reopened.getSubscriptions().size());
        reopened.removeSubscription(weekly.getSubscriptionId());
        assertThrows(ValidationException.class,
            () -> reopened.removeSubscription(weekly.getSubscriptionId()));

        SubscriptionService afterRemoval = new SubscriptionService(new FinancialRepository(file));
        assertEquals(20, afterRemoval.calculateMonthlyCost(), TOLERANCE);
        assertEquals(2, afterRemoval.getSubscriptions().size());
    }

    @Test
    void rejectsUnsupportedSubscriptionFrequency() {
        FinancialRepository repository = new FinancialRepository();
        SubscriptionService subscriptions = new SubscriptionService(repository);

        assertThrows(ValidationException.class,
            () -> subscriptions.addSubscription(new Subscription("Trial", 10, "DAILY", APRIL)));
        assertTrue(repository.getSubscriptions().isEmpty());
    }

    @Test
    void unreadableRecordContentsStartWithAnEmptyRepository(@TempDir Path temp) throws Exception {
        Path file = Files.writeString(temp.resolve("records.ser"), "invalid serialized data");
        FinancialRepository repository = new FinancialRepository(file);
        assertTrue(repository.getEntries().isEmpty());

        FinancialService service = new FinancialService(repository);
        service.addExpense(new Expense(5, APRIL, "Lunch", "Food", "Cafe"));

        assertEquals(1, new FinancialRepository(file).getEntries().size());
    }
}
