import { getCommands } from '../commands/registry';

/** The registered command with this id, or undefined. */
export const getCommand = (id) => getCommands().find((c) => c.id === id);
