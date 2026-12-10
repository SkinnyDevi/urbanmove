package com.urbanmove.analytics.architecture.ports.out.persistence;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.users.UserSortField;
import com.urbanmove.analytics.architecture.model.users.UsersPage;

/** Puerto de salida para consultar métricas paginadas de usuarios sin PII (`dm_users`). */
public interface UsersMartReader {

    UsersPage findUsers(
            PeriodType periodType,
            PeriodId period,
            UserSortField sortBy,
            int limit,
            String cursor);
}
