package com.radionanny.zametki

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Инструментальные тесты для эмулятора: запуск приложения и работа раздела заметок. */
@RunWith(AndroidJUnit4::class)
class NotesFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun appStartsWithNotesScreen() {
        rule.onNodeWithText("Заметки плюс").assertIsDisplayed()
    }

    @Test fun createdNoteAppearsInList() {
        val title = "Тест ${System.currentTimeMillis()}"
        rule.onNodeWithContentDescription("Новая заметка").performClick()
        rule.onNodeWithText("Заголовок").performTextInput(title)
        rule.onNodeWithContentDescription("Назад").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(title).assertIsDisplayed()
    }

    @Test fun monitorRequiresPin() {
        rule.onNodeWithContentDescription("Меню").performClick()
        rule.onNodeWithText("Радионяня").performClick()
        // Без PIN панель недоступна: показывается создание PIN либо ввод PIN.
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText("Создайте PIN-код").fetchSemanticsNodes().isNotEmpty() ||
                rule.onAllNodesWithText("Вход в радионяню").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
