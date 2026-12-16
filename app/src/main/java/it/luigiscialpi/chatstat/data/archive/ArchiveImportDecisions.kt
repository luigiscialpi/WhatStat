package it.luigiscialpi.chatstat.data.archive

import java.io.IOException

/** Traduce le scelte dell'utente in decisioni per il merger, senza fidarsi di input incoerenti. */
internal object ArchiveImportDecisions {
    /** Chat che richiedono una scelta: tutto cio' che il pianificatore non propone come aggiunta. */
    fun conflicts(plans: List<ArchiveChatMergePlan>): List<ArchiveChatMergePlan> = plans.filter { it.default != ArchiveChatDefault.ADD }

    fun defaultAction(plan: ArchiveChatMergePlan): ArchiveImportChatAction =
        when (plan.default) {
            ArchiveChatDefault.ADD -> ArchiveImportChatAction.ADD
            ArchiveChatDefault.MERGE -> ArchiveImportChatAction.MERGE
            ArchiveChatDefault.SKIP -> ArchiveImportChatAction.SKIP
        }

    /**
     * Le chat senza conflitto vengono aggiunte; per le altre vale la scelta dell'utente, o Salta
     * se manca. Scelte per chat inesistenti o senza conflitto, bersagli non validi o ripetuti
     * interrompono l'import prima di qualsiasi modifica.
     */
    fun resolve(
        plans: List<ArchiveChatMergePlan>,
        chosen: List<ArchiveImportChatDecision>,
    ): List<ArchiveChatDecision> {
        val conflictById = conflicts(plans).associateBy { it.incomingChatId }
        val chosenById = chosen.associateBy { it.incomingChatId }
        if (chosenById.size != chosen.size) throw IOException("Archive import choices repeat a chat")
        if (chosenById.keys.any { it !in conflictById }) throw IOException("Archive import choice refers to an unknown chat")

        val usedTargets = mutableSetOf<Long>()
        return plans.map { plan ->
            val conflict = conflictById[plan.incomingChatId]
            if (conflict == null) {
                ArchiveChatDecision(plan.incomingChatId, ArchiveChatAction.ADD)
            } else {
                val choice = chosenById[plan.incomingChatId]
                when (choice?.action ?: ArchiveImportChatAction.SKIP) {
                    ArchiveImportChatAction.SKIP -> {
                        ArchiveChatDecision(plan.incomingChatId, ArchiveChatAction.SKIP)
                    }
                    ArchiveImportChatAction.ADD -> {
                        ArchiveChatDecision(plan.incomingChatId, ArchiveChatAction.ADD)
                    }
                    ArchiveImportChatAction.MERGE -> {
                        ArchiveChatDecision(
                            plan.incomingChatId,
                            ArchiveChatAction.MERGE,
                            existingChatId = requireTarget(conflict, choice?.targetChatId, usedTargets),
                        )
                    }
                    ArchiveImportChatAction.REPLACE -> {
                        ArchiveChatDecision(
                            plan.incomingChatId,
                            ArchiveChatAction.REPLACE,
                            existingChatId = requireTarget(conflict, choice?.targetChatId, usedTargets),
                        )
                    }
                }
            }
        }
    }

    /**
     * Risolve la selezione personalizzata: le chat escluse diventano `SKIP`, le chat selezionate
     * senza conflitto vengono aggiunte e quelle in conflitto seguono le scelte fornite.
     */
    fun resolveSelection(
        plans: List<ArchiveChatMergePlan>,
        selection: ArchiveImportSelection,
    ): List<ArchiveChatDecision> {
        val planIds = plans.map { it.incomingChatId }.toSet()
        if (selection.selectedChatIds.any { it !in planIds }) {
            throw IOException("Archive import selection refers to an unknown chat")
        }
        if (selection.conflictDecisions.any { it.incomingChatId !in selection.selectedChatIds }) {
            throw IOException("Archive import conflict choice refers to an unselected chat")
        }
        val selectedPlans = plans.filter { it.incomingChatId in selection.selectedChatIds }
        val resolvedSelected = resolve(selectedPlans, selection.conflictDecisions).associateBy { it.incomingChatId }
        val decisions =
            plans.map { plan ->
                resolvedSelected[plan.incomingChatId] ?: ArchiveChatDecision(plan.incomingChatId, ArchiveChatAction.SKIP)
            }
        if (decisions.none { it.action != ArchiveChatAction.SKIP }) {
            throw IOException("Archive import selection must accept at least one chat")
        }
        return decisions
    }

    private fun requireTarget(
        plan: ArchiveChatMergePlan,
        target: Long?,
        usedTargets: MutableSet<Long>,
    ): Long {
        if (target == null || plan.candidates.none { it.chatId == target }) {
            throw IOException("Archive import choice has no valid target chat")
        }
        if (!usedTargets.add(target)) throw IOException("Archive import choices use the same target chat twice")
        return target
    }
}
