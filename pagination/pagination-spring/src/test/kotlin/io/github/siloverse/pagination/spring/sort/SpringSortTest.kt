package io.github.siloverse.pagination.spring.sort

import io.github.siloverse.pagination.core.sort.Direction
import io.github.siloverse.pagination.core.sort.SortOrder
import io.github.siloverse.pagination.core.sort.SortRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.data.domain.Sort

class SpringSortTest {

    @Test
    fun `a sort request becomes a Spring sort with the same fields, order and directions`() {
        val sort = SortRequest(listOf(SortOrder("price", Direction.DESC), SortOrder("id"))).toSort()

        assertThat(sort.toList()).containsExactly(
            Sort.Order(Sort.Direction.DESC, "price"),
            Sort.Order(Sort.Direction.ASC, "id"),
        )
    }
}
