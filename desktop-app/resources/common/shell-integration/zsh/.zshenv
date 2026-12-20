# zsh finds this through ZDOTDIR. From here on it has to look where it would have without us.
if [[ -n "${MATERIAL_TERM_ZDOTDIR+set}" ]]; then
    builtin export ZDOTDIR="$MATERIAL_TERM_ZDOTDIR"
    builtin unset MATERIAL_TERM_ZDOTDIR
else
    builtin unset ZDOTDIR
fi

if [[ -o interactive ]]; then
    # The last program may have left its own cursor, or a progress bar if it crashed. This returns to the cursor in the settings.
    __material_term_clean_up() { builtin print -n '\e[0 q\e]9;4;0\a' }
    builtin typeset -ga precmd_functions
    precmd_functions+=(__material_term_clean_up)
fi

if [[ -r "${ZDOTDIR-$HOME}/.zshenv" ]]; then
    builtin source "${ZDOTDIR-$HOME}/.zshenv"
fi
