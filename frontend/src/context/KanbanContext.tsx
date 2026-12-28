/* eslint-disable react-refresh/only-export-components */
import { createContext, useState, useContext, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { useKeyboardMove } from './keyboardMove';
import { readOnlyGuard } from './kanban/readOnlyGuard';
import { useBoards } from './kanban/useBoards';
import { useBoardData } from './kanban/useBoardData';
import { useLayoutActions } from './kanban/useLayoutActions';
import { useTaskActions } from './kanban/useTaskActions';
import { useDragAndDrop } from './kanban/useDragAndDrop';
import type { LooseId } from './kanban/types';
import { CardActionsContext, useCardActions } from './kanban/cardActions';

function useKanbanValue(boardContents: boolean) {
  const [dailyFocusOnly, setDailyFocusOnly] = useState(false);
  const { t } = useTranslation();

  const boards = useBoards({ t });
  const data = useBoardData({
    activeBoardId: boards.activeBoardId,
    wanted: boardContents,
    onBoardsChanged: boards.handleBoardsChanged,
  });
  const error = boards.error ?? data.error;
  const loading = error === null && (boards.activeBoardId === null || data.loading);
  const guard = readOnlyGuard(boards.isViewer, t);
  const shared = { t, ...guard, ...data };
  const layout = useLayoutActions(shared);
  const taskActions = useTaskActions(shared);
  const dragAndDrop = useDragAndDrop({
    moveTask: taskActions.moveTask,
    moveColumn: layout.moveColumn,
    moveRow: layout.moveRow,
    reorderTask: taskActions.reorderTask,
  });

  const keyboardMoveRaw = useKeyboardMove({ columns: data.columns, rows: data.rows, moveTask: taskActions.moveTask });
  const [draggedTaskId, setDraggedTaskId] = useState<LooseId | null>(null);
  const linkFocusId = draggedTaskId ?? keyboardMoveRaw.held?.taskId ?? null;
  const linkFocusTask = linkFocusId === null
    ? null
    : data.tasks.find(task => String(task.id) === String(linkFocusId)) ?? null;

  const keyboardMove = {
    ...keyboardMoveRaw,
    grab: (...args: Parameters<typeof keyboardMoveRaw.grab>) => {
      if (boards.isViewer) return;
      keyboardMoveRaw.grab(...args);
    }
  };

  return {
    boards: boards.boards,
    activeBoard: boards.activeBoard,
    activeBoardId: boards.activeBoardId,
    readOnly: boards.isViewer,
    selectBoard: boards.selectBoard,
    refreshBoards: boards.refreshBoards,
    createBoard: boards.createBoard,
    renameBoard: boards.renameBoard,
    deleteBoard: boards.deleteBoard,
    inviteToBoard: boards.inviteToBoard,
    myInvitations: boards.myInvitations,
    refreshMyInvitations: boards.refreshMyInvitations,
    revokeInvitation: boards.revokeInvitation,
    acceptInvitation: boards.acceptInvitation,
    declineInvitation: boards.declineInvitation,
    removeBoardMember: boards.removeBoardMember,
    columns: data.columns,
    tasks: data.tasks,
    rows: data.rows,
    loading,
    error,
    addTask: taskActions.addTask,
    addColumn: layout.addColumn,
    addRow: layout.addRow,
    updateWipLimit: layout.updateWipLimit,
    updateRowWipLimit: layout.updateRowWipLimit,
    deleteColumn: layout.deleteColumn,
    deleteRow: layout.deleteRow,
    deleteTask: taskActions.deleteTask,
    moveTask: taskActions.moveTask,
    moveColumn: layout.moveColumn,
    moveRow: layout.moveRow,
    refreshTasks: data.refreshTasks,
    refreshBoard: data.refreshBoard,
    updateTaskName: taskActions.updateTaskName,
    updateColumnName: layout.updateColumnName,
    updateRowName: layout.updateRowName,
    getUserWipStatus: taskActions.getUserWipStatus,
    updateUserWipLimit: taskActions.updateUserWipLimit,
    updateTaskCompletion: taskActions.updateTaskCompletion,
    setDailyFocus: taskActions.setDailyFocus,
    dailyFocusOnly,
    setDailyFocusOnly,
    dragAndDrop,
    keyboardMove,
    linkFocusTask,
    setDraggedTaskId
  };
}

export type KanbanValue = ReturnType<typeof useKanbanValue>;

const KanbanContext = createContext<KanbanValue | undefined>(undefined);

export function KanbanProvider({ children, boardContents = true }: { children: ReactNode; boardContents?: boolean }) {
  const value = useKanbanValue(boardContents);
  const cardActions = useCardActions(value);

  return (
    <KanbanContext.Provider value={value}>
      <CardActionsContext.Provider value={cardActions}>{children}</CardActionsContext.Provider>
    </KanbanContext.Provider>
  );
}

export const useKanban = (): KanbanValue => {
  const context = useContext(KanbanContext);
  if (!context) {
    throw new Error('useKanban must be used within a KanbanProvider');
  }
  return context;
};

export default KanbanContext;
