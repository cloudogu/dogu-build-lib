#!/bin/sh
# Deletes the coder workspace $CODER_WS with the token $CODER_TOKEN.
#
# coder delete has no --async flag (coder.com/docs/reference/cli/delete, 2026-10-27) - drop the
# detaching once one ships. It only blocks to stream Terraform's server-side logs, so it runs in
# the background and this script detaches once the log shows "Destroying..." (real teardown, not
# just planned).
set -o errexit
set -o nounset

LOG_FILE="coder-delete.log"
POLL_SECONDS="${CODER_DELETE_POLL_SECONDS:-10}"

# coder create can fail before the workspace exists. Only skip on "not found",
# any other error falls through to coder delete and fails there.
if ! show_output="$(coder show --token "${CODER_TOKEN}" "${CODER_WS}" 2>&1)" \
    && echo "${show_output}" | grep -qi "not found"; then
    echo "coder workspace ${CODER_WS} does not exist, nothing to delete"
    exit 0
fi

# Returns 0 once the deletion is underway or done, else coder delete's exit code.
delete_workspace() {
    coder delete --yes --token "${CODER_TOKEN}" "${CODER_WS}" > "${LOG_FILE}" 2>&1 &
    delete_pid=$!

    found=0
    i=0
    while test "${i}" -lt 150; do
        if grep -qF "Destroying..." "${LOG_FILE}" 2>/dev/null; then
            found=1
            break
        fi
        kill -0 "${delete_pid}" 2>/dev/null || break
        sleep 2
        i=$((i + 1))
    done

    cat "${LOG_FILE}" || true

    if test "${found}" = "1"; then
        echo "coder workspace ${CODER_WS} deletion confirmed underway, detaching"
        kill "${delete_pid}" 2>/dev/null || true
        return 0
    fi
    if kill -0 "${delete_pid}" 2>/dev/null; then
        echo "WARNING: coder workspace ${CODER_WS} delete never showed a Destroying... line after 300s, waiting for coder delete to finish instead of detaching"
    fi
    wait "${delete_pid}"
}

# Prints the status of the workspace's latest build, e.g. "stopping" or "deleting", or nothing.
workspace_status() {
    make --silent install-yq > /dev/null 2>&1 || true
    coder list --token "${CODER_TOKEN}" --search "name:${CODER_WS}" --output json 2>/dev/null \
        | .bin/yq -p json -o yaml '.[] | select(.name == strenv(CODER_WS)) | .latest_build.status' 2>/dev/null \
        || true
}

if delete_workspace; then
    exit 0
fi

# coder answers 409 "already active" while another build of the workspace runs, e.g. the autostop
# from coder create --stop-after or a create that Jenkins aborted. Any other error fails here.
grep -qi "already active" "${LOG_FILE}" || exit 1

status="$(workspace_status)"
i=0
while true; do
    case "${status}" in
        deleting | deleted)
            echo "coder workspace ${CODER_WS} is already being deleted (${status})"
            exit 0
            ;;
        pending | starting | stopping | canceling)
            if test "${i}" -ge 90; then
                echo "coder workspace ${CODER_WS} is still ${status} after 90 checks, giving up"
                exit 1
            fi
            echo "coder workspace ${CODER_WS} has a running build (${status}), waiting for it to finish"
            sleep "${POLL_SECONDS}"
            i=$((i + 1))
            status="$(workspace_status)"
            ;;
        *)
            break
            ;;
    esac
done

echo "retrying the delete of coder workspace ${CODER_WS} (status: ${status:-unknown})"
delete_workspace
