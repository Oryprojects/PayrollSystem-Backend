package com.ofps.service;

/**
 * The company's compensation pay structure was changed in Settings. Published by {@link CompensationStructure} inside the transaction
 * that saved it and handled by {@link CompensationNotifier} after the commit: HR and the other Admins are told, with who and why. A
 * change that was rolled back is never announced, and a notice that cannot be saved can never undo the change.
 *
 * @param actor   the username that made the change
 * @param summary what each changed pay type was and became
 * @param reason  the reason they gave
 */
public record CompensationStructureChange(String actor, String summary, String reason) {
}
