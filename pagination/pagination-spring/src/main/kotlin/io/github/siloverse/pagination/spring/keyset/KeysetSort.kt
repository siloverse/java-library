package io.github.siloverse.pagination.spring.keyset

import io.github.siloverse.pagination.core.keyset.KeysetKeys
import io.github.siloverse.pagination.spring.sort.toSpring
import org.springframework.data.domain.Sort

/** The Spring Data sort for these keys: same columns, same order, same directions as the cursor. */
fun KeysetKeys.toSort(): Sort =
    Sort.by(keys.map { Sort.Order(it.direction.toSpring(), it.property) })
