import { joinLiveSocket, leaveLiveSocket, subscribeLive, type LiveSocketUser, type LiveSubscription } from './liveSocket';

export type ConversationEventType = 'MESSAGE' | 'COMMIT' | 'WELCOME' | 'MEMBERS' | 'DELIVERED' | 'READ' | 'TYPING';

export interface ConversationEvent {
  type: ConversationEventType;
  conversationId: number | null;
  seq: number | null;
  userId: number | null;
}

export function watchConversations(onEvent: (event: ConversationEvent) => void, onLive: () => void): () => void {
  let subscription: LiveSubscription | null = null;
  let connected: { connected: boolean } | null = null;
  const user: LiveSocketUser = {
    onConnect: (client) => {
      connected = client;
      const current = subscribeLive(client, '/user/queue/conversations', (frame) => {
        try {
          onEvent(JSON.parse(frame.body));
        } catch {
          return;
        }
      }, () => {
        if (subscription === current) onLive();
      });
      subscription = current;
    },
  };
  joinLiveSocket(user);
  return () => {
    if (connected?.connected) subscription?.unsubscribe();
    subscription = null;
    leaveLiveSocket(user);
  };
}
