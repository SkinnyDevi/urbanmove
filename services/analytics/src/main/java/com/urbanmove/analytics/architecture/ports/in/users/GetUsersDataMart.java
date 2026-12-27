package com.urbanmove.analytics.architecture.ports.in.users;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.users.UserSortField;
import com.urbanmove.analytics.architecture.model.users.UsersPage;

/** Puerto de entrada: consultar métricas paginadas de usuarios sin PII (`dm_users`). */
public interface GetUsersDataMart {

    Result execute(Query query);

    record Query(
            Caller caller,
            PeriodType periodType,
            PeriodId period,
            UserSortField sortBy,
            int limit,
            String cursor) {
    }

    sealed interface Result permits Result.Success, Result.Forbidden {

        record Success(UsersPage page) implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
