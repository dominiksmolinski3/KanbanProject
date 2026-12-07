const stamp = Date.now();
const NAME = `Lifecycle board ${stamp}`;
const RENAMED = `Renamed board ${stamp}`;
const KEPT = `Kept board ${stamp}`;
const GONE = `Deleted board ${stamp}`;

describe('a board created, renamed and deleted from the UI', () => {
  const switcherNames = () => cy.get('.board-switcher-menu .board-option-name');

  const openSwitcher = () => {
    cy.get('.board-switcher-toggle').click();
    cy.get('.board-switcher-menu').should('be.visible');
  };

  const deleteLeftovers = () => cy.window().then((win) => {
    const headers = { Authorization: `Bearer ${win.localStorage.getItem('token')}` };
    cy.request({ url: '/api/boards', headers, failOnStatusCode: false }).then(({ body }) => {
      (body || [])
        .filter((board) => [NAME, RENAMED, KEPT, GONE].includes(board.name))
        .forEach((board) => cy.request({ method: 'DELETE', url: `/api/boards/${board.id}`, headers, failOnStatusCode: false }));
    });
  });

  const createBoard = (name) => {
    openSwitcher();
    cy.contains('.board-switcher-new', 'New board').click();
    cy.get('.board-switcher-create input').type(name);
    cy.get('.board-switcher-create button[type="submit"]').click();
    cy.get('.board-switcher-name', { timeout: 10000 }).should('have.text', name);
  };

  beforeEach(() => {
    cy.loginAsTestUser();
    cy.visit('/users');
    cy.get('.board-switcher-toggle', { timeout: 15000 }).should('be.visible');
  });

  after(() => {
    cy.loginAsTestUser();
    deleteLeftovers();
  });

  it('creates a board that becomes the active one, and renames it', () => {
    createBoard(NAME);
    cy.get('#board-panel-heading').should('have.text', NAME);
    cy.contains('.board-role', 'You own this board').should('be.visible');

    cy.contains('button', 'Rename').click();
    cy.get('#board-rename-input').should('have.value', NAME).clear().type(RENAMED);
    cy.contains('.board-rename button', 'Save').click();

    cy.get('#board-panel-heading', { timeout: 10000 }).should('have.text', RENAMED);
    cy.get('.board-switcher-name').should('have.text', RENAMED);
    openSwitcher();
    switcherNames().should('contain.text', RENAMED).and('not.contain.text', NAME);
  });

  it('ignores a blank name and keeps the board when the deletion is declined', () => {
    openSwitcher();
    cy.contains('.board-switcher-new', 'New board').click();
    cy.get('.board-switcher-create input').type('   ');
    cy.get('.board-switcher-create button[type="submit"]').click();
    cy.get('.board-switcher-create').should('be.visible');
    cy.get('.board-switcher-create input').clear().type(KEPT);
    cy.get('.board-switcher-create button[type="submit"]').click();
    cy.get('.board-switcher-name', { timeout: 10000 }).should('have.text', KEPT);

    cy.on('window:confirm', () => false);
    cy.get('.board-delete').click();
    cy.get('.board-switcher-name').should('have.text', KEPT);
    openSwitcher();
    switcherNames().should('contain.text', KEPT);
  });

  it('deletes the board after the confirmation and falls back to another one', () => {
    const asked = [];
    cy.on('window:confirm', (text) => {
      asked.push(text);
      return true;
    });
    createBoard(GONE);

    cy.get('.board-delete').click();
    cy.then(() => expect(asked[0]).to.contain(GONE));

    cy.get('.board-switcher-name', { timeout: 10000 }).should('not.have.text', GONE);
    openSwitcher();
    switcherNames().should('not.contain.text', GONE);
    cy.reload();
    openSwitcher();
    switcherNames().should('not.contain.text', GONE);
  });
});
