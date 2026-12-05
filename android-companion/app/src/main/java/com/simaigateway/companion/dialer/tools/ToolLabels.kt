package com.simaigateway.companion.dialer.tools

/** Plain-language names for the Tools settings page. The model sees the registry descriptions, not these. */
object ToolLabels {
    data class Label(val title: String, val summary: String)

    private val byName: Map<String, Label> = mapOf(
        // Files
        "ls" to Label("Browse folders", "See which files are in your workspace or memory."),
        "glob" to Label("Find files by name", "Find files with a name pattern like *.md."),
        "grep" to Label("Search inside files", "Find text inside your files."),
        "read_file" to Label("Read a file", "Open a file and read its contents."),
        "write_file" to Label("Create or save a file", "Create a file, replace it or add to it."),
        "edit_file" to Label("Edit part of a file", "Replace exact text inside an existing file."),
        "delete_file" to Label("Delete a file", "Remove a file from your workspace or memory."),
        "present_file" to Label("Show a file in chat", "Show a file as a card you can tap to open."),
        // Phone
        "list_recent_calls" to Label("Recent calls", "Who called, missed calls and how long calls lasted."),
        "search_contacts" to Label("Find contacts", "Look up saved contacts by name or number."),
        "get_live_call" to Label("Current call", "Whether a call is happening right now and with whom."),
        "list_ai_calls" to Label("AI call history", "Calls the AI answered or made, with summaries."),
        "get_ai_call" to Label("AI call details", "Summary, notes and transcript of one AI call."),
        "search_call_history" to Label("Search AI calls", "Find past AI calls by meaning or keyword."),
        "search_library" to Label("Search Library documents", "Find relevant sections in uploaded PDF, Word, or text files."),
        "list_library_docs" to Label("List Library documents", "Show imported PDF, Word, and text files with IDs and index status."),
        "get_doc_outline" to Label("Document outline", "Show section headings and line ranges of a Library document."),
        "read_library_doc" to Label("Read Library document", "Read specific lines from an imported PDF, Word, or text document."),
        // Rules and automation
        "list_rules" to Label("Read call assistant settings", "Shows the phone-call assistant's persona and incoming-call rules."),
        "propose_rule" to Label("Add a call rule", "Saves when to ring you, let the assistant answer, or decline."),
        "propose_delete_rule" to Label("Remove a call rule", "Deletes a specific incoming-call rule."),
        "propose_automation" to Label("Turn call automation on or off", "Controls whether your saved incoming-call rules are active."),
        "propose_default_instruction" to Label("Set the default call instruction", "Saves what the assistant should do when a rule gives no instructions."),
        "propose_never_ai_number" to Label("Exclude a number from AI answering", "Saves a number the assistant should never answer."),
        "propose_persona" to Label("Change the call assistant persona", "Saves the phone-call assistant's name, voice, language, or other persona settings."),
        "prepare_ai_call" to Label("Start an AI call", "Prepares a call for the AI to make. You review the number and goal, then confirm before it dials."),
        // Internet
        "web_search" to Label("Web search", "Search public web pages with Tavily."),
        "get_weather" to Label("Weather", "Current weather and a three-day forecast."),
        // Images
        "generate_image" to Label("Generate an image", "Create a new image from a text prompt."),
        "edit_image" to Label("Edit an image", "Edit an existing Library image with instructions."),
        // Contacts & SMS additions (Phone & Contacts group)
        "get_contact_details" to Label("Contact details", "View numbers, emails, company, and notes for a saved contact."),
        "create_contact" to Label("Create a contact", "Propose creating a new contact after your approval."),
        "update_contact" to Label("Update a contact", "Propose updating an existing contact after your approval."),
        "compose_sms" to Label("Compose an SMS", "Open your messaging app with a pre-filled recipient and message."),
        // Calendar
        "list_calendars" to Label("List calendars", "See your device calendars, default calendar, and write access."),
        "list_events" to Label("List calendar events", "View upcoming events and recurring occurrences in a date range."),
        "search_events" to Label("Search calendar events", "Find calendar events by title, description, location, or organizer."),
        "check_availability" to Label("Check calendar availability", "Find free time slots across your accessible calendars."),
        "create_event" to Label("Create calendar event", "Propose a new calendar event after your approval."),
        "update_event" to Label("Update calendar event", "Propose edits to an existing event or occurrence after your approval."),
        "delete_event" to Label("Delete calendar event", "Propose deleting an event or occurrence after your approval."),
        // Notifications
        "get_notifications" to Label("Recent notifications", "View recent notifications from allowed apps."),
        "search_notifications" to Label("Search notifications", "Search local notification history by text, sender, or app."),
        "summarize_notifications" to Label("Summarize notifications", "Group recent notifications by app for quick review."),
        "prepare_notification_reply" to Label("Reply to notification", "Propose a direct notification reply after your approval."),
        // Apps
        "list_apps" to Label("List installed apps", "See launchable apps available on this device."),
        "search_apps" to Label("Search apps", "Find a launchable app by name or package."),
        "open_app" to Label("Open an app", "Launch a selected app on your device."),
        // Alarms & Timers
        "set_alarm" to Label("Set an alarm", "Open or set an alarm in your clock app."),
        "set_timer" to Label("Set a timer", "Start a countdown timer in your clock app."),
        "show_alarms" to Label("Show alarms", "Open your clock app's alarms list."),
        // Maps & Navigation
        "search_location" to Label("Search locations", "Search for a place or address in your maps app."),
        "start_navigation" to Label("Start navigation", "Start turn-by-turn navigation to a destination."),
        // Device
        "get_device_status" to Label("Device status", "Check battery level, charging state, and network connectivity."),
        "open_settings" to Label("Open device settings", "Open a supported Android settings page."),
    )

    fun has(nativeName: String) = nativeName in byName

    fun of(def: ToolDefinition): Label =
        byName[def.nativeName] ?: Label(def.nativeName.replace('_', ' ').replaceFirstChar { it.uppercase() }, def.compactDescription(90))

    /** Maps a raw availability reason to something a person can act on; null hides internal-only reasons. */
    fun friendlyStatus(reason: String?): String? = when {
        reason == null -> null
        "READ_CALL_LOG" in reason -> "Needs call log permission"
        "READ_CONTACTS" in reason -> "Needs contacts permission"
        "WRITE_CONTACTS" in reason -> "Needs contacts write permission"
        "READ_CALENDAR" in reason -> "Needs calendar read permission"
        "WRITE_CALENDAR" in reason -> "Needs calendar write permission"
        "Notification access" in reason || "notification access" in reason -> "Needs notification access"
        "Device is locked" in reason -> "Unlock device to use"
        "Dialo AI is off" in reason -> "Dialo AI is off"
        "Tavily" in reason -> "Needs a Tavily API key"
        "disabled in settings" in reason -> "Turned off"
        "VFS" in reason -> null
        else -> reason
    }
}
