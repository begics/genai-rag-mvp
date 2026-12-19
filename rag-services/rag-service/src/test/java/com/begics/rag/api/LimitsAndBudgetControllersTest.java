package com.begics.rag.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.preparation.scholarly.ScholarlyImportService;
import com.begics.rag.service.UserBudgetService;
import com.begics.rag.store.UserBudgetStore;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class LimitsAndBudgetControllersTest {
  private final UserBudgetStore store = mock(UserBudgetStore.class);
  private final TestingAuthenticationToken user = new TestingAuthenticationToken("admin", "");
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
      new LimitsController(DocumentLimits.defaults(), imports(null), catalog(null)),
      new UserBudgetController(new UserBudgetService(store)))
      .setControllerAdvice(new ApiExceptionHandler()).build();

  @Test
  void exposesTheConfiguredDocumentLimits() throws Exception {
    mvc.perform(get("/api/limits"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.fileBytes").value(DocumentLimits.defaults().fileBytes()))
        .andExpect(jsonPath("$.batchFiles").value(DocumentLimits.defaults().batchFiles()))
        .andExpect(jsonPath("$.extractedCharacters").value(DocumentLimits.defaults().extractedCharacters()))
        .andExpect(jsonPath("$.batchBytes").value(DocumentLimits.defaults().batchBytes()))
        .andExpect(jsonPath("$.storageBytes").value(DocumentLimits.defaults().storageBytes()))
        .andExpect(jsonPath("$.indexBytes").value(DocumentLimits.defaults().indexBytes()))
        .andExpect(jsonPath("$.indexFileBytes").value(com.begics.rag.storage.S3DocumentReader.MAX_INDEX_DOCUMENT_BYTES))
        .andExpect(jsonPath("$.maxAttempts").value(com.begics.rag.store.IndexingJobStore.MAX_PROCESSING_ATTEMPTS))
        .andExpect(jsonPath("$.paperImport.arxiv").value(false))
        .andExpect(jsonPath("$.paperImport.doi").value(false))
        .andExpect(jsonPath("$.catalogSearch").value(false));
  }

  @Test
  void reportsWhichPaperImportsAreTurnedOn() throws Exception {
    var service = mock(ScholarlyImportService.class);
    when(service.availability()).thenReturn(new ScholarlyImportService.Availability(true, false));
    MockMvcBuilders.standaloneSetup(new LimitsController(DocumentLimits.defaults(), imports(service),
        catalog(mock(com.begics.rag.catalog.CatalogSearchService.class)))).build()
        .perform(get("/api/limits"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.paperImport.arxiv").value(true))
        .andExpect(jsonPath("$.paperImport.doi").value(false))
        .andExpect(jsonPath("$.catalogSearch").value(true));
  }

  private static ObjectProvider<com.begics.rag.catalog.CatalogSearchService> catalog(
      com.begics.rag.catalog.CatalogSearchService service) {
    var beans = new StaticListableBeanFactory();
    if (service != null) beans.addBean("catalogSearchService", service);
    return beans.getBeanProvider(com.begics.rag.catalog.CatalogSearchService.class);
  }

  private static ObjectProvider<ScholarlyImportService> imports(ScholarlyImportService service) {
    var beans = new StaticListableBeanFactory();
    if (service != null) {
      beans.addBean("scholarlyImportService", service);
    }
    return beans.getBeanProvider(ScholarlyImportService.class);
  }

  @Test
  void showsTheOwnBudgetSummary() throws Exception {
    when(store.summary("admin")).thenReturn(
        new UserBudgetStore.Summary(new BigDecimal("10.00"), new BigDecimal("2.50"), 4, 1));
    mvc.perform(get("/api/budget").principal(user))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.budgetChf").value(10.00))
        .andExpect(jsonPath("$.calls").value(4));
  }

  @Test
  void rejectsInvalidBudgetRequestsWithTheReasonAndCreatesValidOnes() throws Exception {
    when(store.summary("admin")).thenReturn(
        new UserBudgetStore.Summary(new BigDecimal("10.00"), BigDecimal.ZERO, 0, 0));
    mvc.perform(post("/api/budget/requests").principal(user).contentType(MediaType.APPLICATION_JSON)
        .content("{\"requestedChf\":-1}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.detail").value("Enter a positive CHF amount with at most two decimals"));
    mvc.perform(post("/api/budget/requests").principal(user).contentType(MediaType.APPLICATION_JSON)
        .content("{\"requestedChf\":5.00}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.detail").value("Requested total must exceed the current budget"));
    mvc.perform(post("/api/budget/requests").principal(user).contentType(MediaType.APPLICATION_JSON)
        .content("{\"requestedChf\":25.00}"))
        .andExpect(status().isCreated());
    verify(store).request("admin", new BigDecimal("25.00"));
  }

  @Test
  void anExistingOpenRequestIsAConflict() throws Exception {
    when(store.summary("admin")).thenReturn(
        new UserBudgetStore.Summary(new BigDecimal("10.00"), BigDecimal.ZERO, 0, 0));
    org.mockito.Mockito.doThrow(new IllegalStateException("A request is already pending"))
        .when(store).request(any(), any());
    mvc.perform(post("/api/budget/requests").principal(user).contentType(MediaType.APPLICATION_JSON)
        .content("{\"requestedChf\":25.00}"))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value("A request is already pending"));
  }

  @Test
  void listsAndDecidesRequestsAndReportsAlreadyDecidedAsConflict() throws Exception {
    UUID open = UUID.randomUUID();
    UUID decided = UUID.randomUUID();
    when(store.requests(null)).thenReturn(List.of());
    when(store.decide(open, "admin", true)).thenReturn(true);
    when(store.decide(open, "admin", false)).thenReturn(true);
    when(store.decide(decided, "admin", true)).thenReturn(false);
    mvc.perform(get("/api/admin/budgets/requests").principal(user))
        .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
    mvc.perform(post("/api/admin/budgets/requests/" + open + "/approve").principal(user))
        .andExpect(status().isNoContent());
    mvc.perform(post("/api/admin/budgets/requests/" + open + "/reject").principal(user))
        .andExpect(status().isNoContent());
    mvc.perform(post("/api/admin/budgets/requests/" + decided + "/approve").principal(user))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").value("Request is missing or already decided"));
  }

  @Test
  void listsTheOwnRequests() throws Exception {
    when(store.requests("admin")).thenReturn(List.of());
    mvc.perform(get("/api/budget/requests").principal(user)).andExpect(status().isOk());
  }
}
