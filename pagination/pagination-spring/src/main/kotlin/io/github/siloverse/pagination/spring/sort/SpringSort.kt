package io.github.siloverse.pagination.spring.sort

import io.github.siloverse.pagination.core.sort.Direction
import io.github.siloverse.pagination.core.sort.SortRequest
import org.springframework.data.domain.Sort

/** The Spring Data sort for a validated request: same fields, same order, same directions. */
fun SortRequest.toSort(): Sort =
    Sort.by(orders.map { Sort.Order(it.direction.toSpring(), it.field) })

internal fun Direction.toSpring(): Sort.Direction =
    if (this == Direction.ASC) Sort.Direction.ASC else Sort.Direction.DESC
