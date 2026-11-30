
package com.iccs.knowledge_ai.dto;

import java.util.List;

public record NavigationMenu(

        Long sourceId,

        String title,

        String description,

        List<Topic> topics

) {

    // Existing navigation structure.
    // Retained temporarily for backward compatibility.

    public record Topic(

            String title,

            String description,

            List<Question> questions

    ) {
    }

    public record Question(

            String label,

            String question

    ) {
    }

    // ==========================================
    // PREDEFINED CHATBOT NAVIGATION
    // ==========================================

    public record MainMenu(

            String id,

            String title,

            String icon,

            List<SubMenu> subMenus

    ) {
    }

    // ==========================================
    // SUBMENU
    // ==========================================

    public record SubMenu(

            String id,

            String title,

            List<QuickQuestion> quickQuestions

    ) {
    }

    // ==========================================
    // QUICK QUESTION
    // ==========================================

    public record QuickQuestion(

            String id,

            String label,

            String question

    ) {
    }
}
