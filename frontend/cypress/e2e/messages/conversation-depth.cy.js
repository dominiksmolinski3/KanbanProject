const PIN = '246810';
const PIXEL = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg==';

const setUpMessaging = ({ account, pin }) => {
  const dialog = () => cy.get('[role="dialog"]');
  cy.visit('/');
  cy.get('input[type="email"]').first().type(account.email);
  cy.get('input[type="password"]').first().type(account.password);
  cy.contains('button', 'Sign In').click();
  cy.url().should('include', '/board');
  cy.visit('/sessions');
  cy.window().then((win) => Promise.all(['kanban-messaging-keys', 'kanban-messaging-archive'].map((name) =>
    new Promise((resolve) => {
      const request = win.indexedDB.deleteDatabase(name);
      request.onsuccess = resolve;
      request.onerror = resolve;
      request.onblocked = resolve;
    }))));
  cy.reload();
  cy.contains('h2', 'Encrypted messages', { timeout: 15000 }).closest('section')
    .should(($panel) => expect($panel.text()).to.match(/Set up on this browser|Start over/)).then(($panel) => {
      const button = $panel.text().includes('Start over') ? 'Start over' : 'Set up on this browser';
      cy.wrap($panel).contains('button', button).click();
      dialog().contains('button', button).click();
    });
  dialog().find('#messaging-pin').type(pin);
  dialog().find('#messaging-pin-repeat').type(pin);
  dialog().contains('button', 'Finish setup').click();
  cy.get('[role="dialog"]', { timeout: 30000 }).should('not.exist');
  cy.contains('This browser is set up for encrypted messages.', { timeout: 15000 });
};

const memberOrigin = () => Cypress.config('baseUrl').replace('localhost', '127.0.0.1');

const main = () => cy.get('.thread', { timeout: 30000 });

const say = (text) => {
  main().find('textarea[aria-label="Message"]', { timeout: 30000 }).should('not.be.disabled').type(`${text}{enter}`);
  cy.contains('.thread .message-row.is-mine .message-text', text, { timeout: 30000 });
};

describe('Encrypted conversation depth', () => {
  it('threads, files, disappearing messages and search reach the other person', () => {
    const stamp = Date.now();
    const root = `Release plan ${stamp}`;
    const reply = `Thread answer ${stamp}`;
    const picture = `pixel-${stamp}.png`;
    const timed = `Gone soon ${stamp}`;

    cy.fixture('test-account').then((owner) => cy.fixture('member-account').then((member) => {
      setUpMessaging({ account: owner, pin: PIN });
      cy.origin(memberOrigin(), { args: { account: member, pin: PIN } }, ({ account, pin }) => {
        const dialog = () => cy.get('[role="dialog"]');
        cy.visit('/', { onBeforeLoad: (win) => win.localStorage.clear() });
        cy.clearCookies();
        cy.get('input[type="email"]').first().should('be.visible').and('not.be.disabled').type(account.email);
        cy.get('input[type="password"]').first().type(account.password);
        cy.contains('button', 'Sign In').click();
        cy.url().should('include', '/board');
        cy.visit('/sessions');
        cy.window().then((win) => Promise.all(['kanban-messaging-keys', 'kanban-messaging-archive'].map((name) =>
          new Promise((resolve) => {
            const request = win.indexedDB.deleteDatabase(name);
            request.onsuccess = resolve;
            request.onerror = resolve;
            request.onblocked = resolve;
          }))));
        cy.reload();
        cy.contains('h2', 'Encrypted messages', { timeout: 15000 }).closest('section')
          .should(($panel) => expect($panel.text()).to.match(/Set up on this browser|Start over/)).then(($panel) => {
            const button = $panel.text().includes('Start over') ? 'Start over' : 'Set up on this browser';
            cy.wrap($panel).contains('button', button).click();
            dialog().contains('button', button).click();
          });
        dialog().find('#messaging-pin').type(pin);
        dialog().find('#messaging-pin-repeat').type(pin);
        dialog().contains('button', 'Finish setup').click();
        cy.get('[role="dialog"]', { timeout: 30000 }).should('not.exist');
        cy.contains('This browser is set up for encrypted messages.', { timeout: 15000 });
      });

      cy.visit('/messages');
      cy.contains('button', 'New').click();
      cy.get('[role="dialog"]').contains('label', member.username, { timeout: 15000 }).find('input').check();
      cy.get('[role="dialog"]').contains('button', 'Start').click();
      cy.get('[role="dialog"]').should('not.exist');
      say(root);

      cy.contains('.thread .message-text', root).closest('.message-row')
        .find('button[aria-label="Message actions"]').click({ force: true });
      cy.contains('[role="menuitem"]', 'Reply in thread').click();
      cy.get('.thread-panel textarea[aria-label="Message"]').should('not.be.disabled').type(`${reply}{enter}`);
      cy.contains('.thread-panel .message-text', reply, { timeout: 30000 });
      cy.get('.thread-panel button[aria-label="Close"]').click();
      main().contains('.message-text', reply).should('not.exist');
      main().contains('.message-thread-link', 'Replies: 1');

      main().find('.composer input[type="file"]').selectFile({
        contents: Cypress.Buffer.from(PIXEL, 'base64'),
        fileName: picture,
        mimeType: 'image/png',
      }, { force: true });
      main().find(`ul[aria-label="Files to send"]`).contains(picture);
      main().find('button[aria-label="Send"]').click();
      main().find(`img.message-file-image[alt="${picture}"]`, { timeout: 30000 });

      main().find('button[aria-label="Conversation details"]').click();
      cy.get('section[aria-label="Disappearing messages"] select').select('1 hour');
      main().find('.thread-disappear', { timeout: 30000 });
      cy.get('aside[aria-label="Details"] button[aria-label="Close"]').click();
      say(timed);
      cy.contains('.thread .message-text', timed).closest('.message-row').find('.message-expiry');

      cy.origin(memberOrigin(), { args: { owner: owner.username, root, reply, picture, timed, stamp } },
        ({ owner: ownerName, root: rootText, reply: replyText, picture: pictureName, timed: timedText, stamp: word }) => {
          cy.visit('/messages');
          cy.contains('.conversation-row', ownerName, { timeout: 30000 }).click();
          const thread = () => cy.get('.thread', { timeout: 30000 });

          thread().contains('.message-text', timedText, { timeout: 30000 })
            .closest('.message-row').find('.message-expiry');
          thread().find('.thread-disappear');

          thread().find(`img.message-file-image[alt="${pictureName}"]`, { timeout: 30000 })
            .should(($image) => expect($image[0].naturalWidth).to.equal(1));

          thread().contains('.message-text', rootText).closest('.message-row')
            .contains('.message-thread-link', 'Replies: 1').click();
          cy.contains('.thread-panel .message-text', replyText, { timeout: 30000 });
          cy.get('.thread-panel button[aria-label="Close"]').click();

          cy.visit('/messages');
          cy.get('input[type="search"]').type(String(word));
          cy.contains('.conversation-hit-snippet', rootText, { timeout: 30000 }).click();
          cy.get('.thread').contains('.message-text', rootText);
        });
    }));
  });
});
