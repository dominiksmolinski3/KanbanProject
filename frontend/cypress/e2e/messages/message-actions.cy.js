const PIN = '246810';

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

const actOn = (text, item) => {
  cy.contains('.thread .message-text', text).closest('.message-row')
    .find('button[aria-label="Message actions"]').click({ force: true });
  if (item.startsWith('React with')) cy.get(`[role="menu"] [aria-label="${item}"]`).click();
  else cy.get('[role="menu"]').contains('[role="menuitem"]', item).click();
};

const startWith = (name) => {
  cy.visit('/messages');
  cy.contains('button', 'New').click();
  cy.get('[role="dialog"]').contains('label', name, { timeout: 15000 }).find('input').check();
  cy.get('[role="dialog"]').contains('button', 'Start').click();
  cy.get('[role="dialog"]').should('not.exist');
};

describe('Acting on encrypted messages', () => {
  after(() => {
    cy.fixture('member-account').then((member) => cy.request('POST', '/api/auth/login',
      { email: member.email, password: member.password }).then(({ body }) => {
      const auth = { Authorization: `Bearer ${body.token}` };
      cy.request({ url: '/api/blocks', headers: auth }).then(({ body: blocked }) => {
        blocked.forEach((person) => cy.request({ method: 'DELETE', url: `/api/blocks/${person.userId}`, headers: auth }));
      });
    }));
  });

  it('reactions, edits and deletions reach the other person, and a block can be undone', () => {
    const stamp = Date.now();
    const liked = `Liked ${stamp}`;
    const draft = `Draft ${stamp}`;
    const fixed = `Fixed ${stamp}`;
    const regret = `Regret ${stamp}`;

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

      startWith(member.username);
      say(liked);
      say(draft);
      say(regret);

      actOn(liked, 'React with 👍');
      cy.contains('.thread .message-text', liked).closest('.message-row')
        .find('button[aria-label="👍: 1"]', { timeout: 30000 }).should('have.attr', 'aria-pressed', 'true');

      actOn(draft, 'Edit');
      main().contains('Editing your message');
      main().find('textarea[aria-label="Message"]').clear().type(`${fixed}{enter}`);
      cy.contains('.thread .message-text', fixed, { timeout: 30000 }).closest('.message-row').contains('edited');
      main().contains('.message-text', draft).should('not.exist');

      actOn(regret, 'Delete');
      main().contains('.message-text', regret).should('not.exist');
      main().contains('This message was deleted');

      cy.origin(memberOrigin(), { args: { owner: owner.username, liked, fixed, regret } },
        ({ owner: ownerName, liked: likedText, fixed: fixedText, regret: regretText }) => {
          cy.visit('/messages');
          cy.contains('.conversation-row', ownerName, { timeout: 30000 }).click();
          const thread = () => cy.get('.thread', { timeout: 30000 });

          thread().contains('.message-text', likedText, { timeout: 30000 }).closest('.message-row')
            .find('button[aria-label="👍: 1"]', { timeout: 30000 }).should('have.attr', 'aria-pressed', 'false');
          thread().contains('.message-text', fixedText, { timeout: 30000 }).closest('.message-row').contains('edited');
          thread().contains('.message-text', regretText).should('not.exist');
          thread().contains('This message was deleted');

          thread().find('button[aria-label="Conversation details"]').click();
          cy.contains('button', `Block ${ownerName}`).click();
          cy.contains('.conversation-row', ownerName, { timeout: 30000 }).should('not.exist');
        });

      cy.visit('/messages');
      cy.contains('.conversation-row', member.username, { timeout: 30000 }).should('not.exist');
      cy.contains('button', 'New').click();
      cy.get('[role="dialog"]').contains('label', member.username).should('not.exist');
      cy.get('[role="dialog"]').contains('button', 'Cancel').click();

      cy.origin(memberOrigin(), { args: { owner: owner.username } }, ({ owner: ownerName }) => {
        cy.visit('/sessions');
        cy.contains('section', 'Blocked people', { timeout: 30000 }).within(() => {
          cy.contains('li', ownerName).contains('button', 'Unblock').click();
        });
        cy.contains('section', 'Blocked people').should('not.exist');
      });

      cy.visit('/messages');
      cy.contains('button', 'New').click();
      cy.get('[role="dialog"]').contains('label', member.username, { timeout: 15000 });
    }));
  });
});
