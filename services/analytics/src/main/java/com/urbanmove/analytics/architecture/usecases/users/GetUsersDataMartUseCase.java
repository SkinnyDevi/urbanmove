package com.urbanmove.analytics.architecture.usecases.users;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.users.UserSortField;
import com.urbanmove.analytics.architecture.ports.in.users.GetUsersDataMart;
import com.urbanmove.analytics.architecture.ports.out.persistence.UsersMartReader;
import java.util.Objects;

/** Caso de uso: consultar métricas paginadas de usuarios sin PII (`dm_users`). */
public final class GetUsersDataMartUseCase implements GetUsersDataMart {

    private static final int DEFAULT_LIMIT = 50;

    private final UsersMartReader usersMartReader;

    public GetUsersDataMartUseCase(UsersMartReader usersMartReader) {
        this.usersMartReader = Objects.requireNonNull(usersMartReader, "usersMartReader");
    }

    @Override
    public Result execute(Query query) {
        if (query.caller() == null || !query.caller().hasRole(Role.ADMIN)) {
            return new Result.Forbidden();
        }
        PeriodType periodType = query.periodType() != null ? query.periodType() : PeriodType.DAY;
        UserSortField sortBy = query.sortBy() != null ? query.sortBy() : UserSortField.RIDES_COUNT;
        int limit = query.limit() > 0 ? query.limit() : DEFAULT_LIMIT;
        return new Result.Success(usersMartReader.findUsers(
                periodType,
                query.period(),
                sortBy,
                limit,
                query.cursor()));
    }
}
