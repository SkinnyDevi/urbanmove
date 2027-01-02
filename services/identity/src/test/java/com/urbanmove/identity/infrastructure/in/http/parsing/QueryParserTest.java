package com.urbanmove.identity.infrastructure.in.http.parsing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.UserFilter;
import com.urbanmove.identity.infrastructure.in.http.answer.ApiProblem;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class QueryParserTest {

    @Test
    void parseListQueryValidatesAllQueryParametersTogether() {
        Map<String, String> params = Map.of("role", "superuser", "status", "ARCHIVED", "limit", "500", "cursor", "   ");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> QueryParser.parseListQuery(params::get));

        List<String> fields = errorFields(problem);
        assertTrue(fields.containsAll(List.of("role", "status", "limit", "cursor")), fields.toString());
    }

    @Test
    void parseListQueryAppliesDefaultsAndParsesValidParams() {
        QueryParser.ParsedListQuery defaults = QueryParser.parseListQuery(_ -> null);
        assertEquals(Optional.empty(), defaults.filter().role());
        assertEquals(Optional.empty(), defaults.filter().state());
        assertEquals(50, defaults.page().limit());
        assertEquals(Optional.empty(), defaults.page().cursor());

        Map<String, String> params = Map.of("role", "admin", "status", "ACTIVE", "limit", "25", "cursor", "abc");
        QueryParser.ParsedListQuery custom = QueryParser.parseListQuery(params::get);
        assertEquals(Optional.of(Role.ADMIN), custom.filter().role());
        assertEquals(Optional.of(UserFilter.State.ACTIVE), custom.filter().state());
        assertEquals(25, custom.page().limit());
        assertEquals(Optional.of("abc"), custom.page().cursor());
    }

    @SuppressWarnings("unchecked")
    private static List<String> errorFields(ApiProblem problem) {
        List<ApiProblem.FieldError> errors = (List<ApiProblem.FieldError>) problem.extensions().get("errors");
        return errors.stream().map(ApiProblem.FieldError::field).toList();
    }
}
