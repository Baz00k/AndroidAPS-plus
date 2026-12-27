package app.aaps.plus.closedloop.sim.data

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class DelimitedTableTest {

    private fun rows(text: String, vararg names: String) = DelimitedTable.of(text, ',').rows(*names).toList()

    @Test
    fun `quoted cells may hold the delimiter and escaped quotes`() {
        assertThat(rows("a,b,c\n\"x, y\",\"say \"\"hi\"\"\",3\n\"\",\"\"\"\",\"z\"", "a", "b", "c"))
            .containsExactly(listOf("x, y", "say \"hi\"", "3"), listOf(null, "\"", "z")).inOrder()
    }

    @Test
    fun `a byte order mark, Windows line ends and blank lines are no data`() {
        assertThat(rows("\uFEFF\"a\",b\r\n1,2\r\n\r\n\"3\",\"4\"\r\n", "a", "b")).containsExactly(listOf("1", "2"), listOf("3", "4")).inOrder()
    }

    @Test
    fun `short rows lack cells, long ones have too many, and columns come in the order asked for`() {
        assertThat(rows("a,b,c\n1\n1,2,3,4\n , 5 ,", "c", "b")).containsExactly(listOf(null, null), listOf("3", "2"), listOf(null, "5")).inOrder()
        assertThat(assertThrows<IllegalArgumentException> { rows("a,b\n1,2", "a", "d") }).hasMessageThat().contains("No column d")
    }
}
