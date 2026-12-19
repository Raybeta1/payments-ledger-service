// A successful HTTP status alone does not establish that the intended transfer posted.
export function isPostedTransfer(response, request) {
  if (response.status !== 201) return false;
  try {
    const body = response.json();
    return typeof body?.id === 'string' && body.id.trim().length > 0
      && body.kind === 'TRANSFER' && body.status === 'POSTED'
      && body.fromAccountId === request.fromAccountId && body.toAccountId === request.toAccountId
      && body.amount === request.amount && body.currency === request.currency;
  } catch (_) {
    return false;
  }
}
