import type { Client } from '@stomp/stompjs';
import type { Id } from '../types/api';
import { joinLiveSocket, leaveLiveSocket, subscribeLive, type LiveSocketUser, type LiveSubscription } from './liveSocket';

export interface BoardEvent {
  type: string;
  boardId: Id;
}

type BoardEventHandler = (event: BoardEvent) => void;

type Watched = 'board' | 'boards';

export default class BoardEvents {
  client: Client | null = null;
  subscription: LiveSubscription | null = null;
  boardsSubscription: LiveSubscription | null = null;
  onBoardsChanged: (() => void) | null = null;
  boardId: Id | null = null;
  onEvent: BoardEventHandler | null = null;
  onLive: ((watched: Watched) => void) | null = null;

  private readonly socketUser: LiveSocketUser = {
    onConnect: (client) => {
      this.client = client;
      this.subscription = null;
      this.boardsSubscription = null;
      this.subscribe();
    },
  };

  watch(boardId: Id, onEvent: BoardEventHandler, onBoardsChanged?: () => void,
    onLive?: (watched: Watched) => void) {
    this.onEvent = onEvent;
    this.onLive = onLive ?? null;
    this.onBoardsChanged = onBoardsChanged ?? null;
    this.boardId = boardId;

    if (this.client) {
      this.unsubscribeFromBoard();
      this.subscribe();
      return;
    }

    this.client = joinLiveSocket(this.socketUser);
  }

  private subscribe() {
    if (!this.client || !this.client.connected || this.boardId == null) {
      return;
    }
    if (!this.boardsSubscription) {
      const notices = subscribeLive(this.client, '/user/queue/boards', () => {
        this.onBoardsChanged?.();
      }, () => {
        if (this.boardsSubscription === notices) {
          this.onLive?.('boards');
        }
      });
      this.boardsSubscription = notices;
    }
    const topic = subscribeLive(this.client, `/topic/boards.${this.boardId}`, (frame) => {
      if (!this.onEvent) {
        return;
      }
      try {
        this.onEvent(JSON.parse(frame.body));
      } catch {
        // A frame this client cannot read is a frame it cannot act on; the board is still correct.
      }
    }, () => {
      if (this.subscription === topic) {
        this.onLive?.('board');
      }
    });
    this.subscription = topic;
  }

  private unsubscribeFromBoard() {
    if (this.client?.connected) {
      this.subscription?.unsubscribe();
    }
    this.subscription = null;
  }

  stop() {
    this.unsubscribeFromBoard();
    if (this.client?.connected) {
      this.boardsSubscription?.unsubscribe();
    }
    this.boardsSubscription = null;
    this.onBoardsChanged = null;
    if (this.client) {
      leaveLiveSocket(this.socketUser);
      this.client = null;
    }
    this.onEvent = null;
    this.onLive = null;
    this.boardId = null;
  }
}
