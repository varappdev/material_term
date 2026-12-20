# fish finds this through XDG_DATA_DIRS. Other programs should see that as it was.
if set -q MATERIAL_TERM_XDG_DATA_DIRS
    set -gx XDG_DATA_DIRS $MATERIAL_TERM_XDG_DATA_DIRS
    set -e MATERIAL_TERM_XDG_DATA_DIRS
else
    set -e XDG_DATA_DIRS
end

status is-interactive; or exit

# Waits for the first prompt, so that what config.fish chooses comes first.
function __material_term_cursor_setup --on-event fish_prompt
    functions -e __material_term_cursor_setup
    # In vi mode fish asks for a steady cursor, unless these say otherwise.
    if test "$MATERIAL_TERM_CURSOR_BLINKING" = true
        set -q fish_cursor_default; or set -g fish_cursor_default block blink
        set -q fish_cursor_insert; or set -g fish_cursor_insert line blink
        set -q fish_cursor_replace_one; or set -g fish_cursor_replace_one underscore blink
        set -q fish_cursor_replace; or set -g fish_cursor_replace underscore blink
        set -q fish_cursor_visual; or set -g fish_cursor_visual block blink
        # It has already asked for the cursor of this prompt.
        functions -q fish_vi_cursor_handle; and fish_vi_cursor_handle
    end
    set -e MATERIAL_TERM_CURSOR_BLINKING
end

# The last program may have left its own cursor, or a progress bar if it crashed. This returns to the cursor in the settings.
function __material_term_clean_up --on-event fish_prompt
    printf '\e]9;4;0\a'
    # In vi mode fish chooses the cursor itself.
    contains -- "$fish_key_bindings" fish_vi_key_bindings fish_hybrid_key_bindings
    or printf '\e[0 q'
end
