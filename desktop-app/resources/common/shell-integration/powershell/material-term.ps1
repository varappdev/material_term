# Runs after the profile, which may have made its own prompt.
$global:__MaterialTermPrompt = $function:prompt
function global:prompt {
    # First, because prompts look at the status of the last command.
    & $global:__MaterialTermPrompt
    # The last program may have left its own cursor, or a progress bar if it crashed. This returns to the cursor in the settings.
    [Console]::Write("$([char]27)[0 q$([char]27)]9;4;0$([char]7)")
}
