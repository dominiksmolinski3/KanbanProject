import type { Task } from '../../types/api';

export type LinkRole = 'child' | 'parent' | null;

export function linkRoleOf(task: Task, focusTask: Task | null | undefined): LinkRole {
  if (focusTask && (focusTask.childTaskIds || []).some((id) => String(id) === String(task.id))) {
    return 'child';
  }
  if (focusTask && String(focusTask.parentTaskId) === String(task.id)) {
    return 'parent';
  }
  return null;
}
