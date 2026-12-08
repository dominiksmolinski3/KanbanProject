const openBench = () => {
  cy.get('button.bench-toggle').click();
  cy.get('.bench-container').should('have.class', 'open');
};

const myCard = (name) => cy.contains('.bench .user-card', name, { timeout: 15000 });

describe('Team bench', () => {
  afterEach(() => {
    cy.window().then((win) => {
      const token = win.localStorage.getItem('token');
      if (!token) return;
      cy.request({ url: '/api/users/me', headers: { Authorization: `Bearer ${token}` } }).then(({ body }) =>
        cy.request({
          method: 'PATCH',
          url: `/api/users/${body.id}/wip-limit`,
          headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
          body: 'null',
        }));
    });
  });

  it('sets a personal WIP limit that survives a reload, and clears it again', () => {
    cy.fixture('test-account').then((owner) => {
      cy.loginAsTestUser();
      openBench();

      myCard(owner.username).find('button[aria-label="Edit WIP limit"]').click();
      myCard(owner.username).find('input[aria-label="WIP Limit"]').clear().type('3').should('have.value', '3');
      myCard(owner.username).find('button[aria-label="Save WIP limit"]').click();
      myCard(owner.username).find('.wip-limit-display').should('contain', 'WIP Limit: 3');

      cy.reload();
      openBench();
      myCard(owner.username).find('.wip-limit-display').should('contain', 'WIP Limit: 3');

      myCard(owner.username).find('button[aria-label="Edit WIP limit"]').click();
      myCard(owner.username).find('input[aria-label="WIP Limit"]').clear();
      myCard(owner.username).find('button[aria-label="Save WIP limit"]').click();
      myCard(owner.username).find('.wip-limit-display').should('contain', 'WIP Limit: ∞');
    });
  });

  it('cancelling an edit keeps the limit that was there', () => {
    cy.fixture('test-account').then((owner) => {
      cy.loginAsTestUser();
      openBench();

      myCard(owner.username).find('button[aria-label="Edit WIP limit"]').click();
      myCard(owner.username).find('input[aria-label="WIP Limit"]').clear().type('7');
      myCard(owner.username).find('button[aria-label="Cancel"]').click();
      myCard(owner.username).find('.wip-limit-display').should('contain', 'WIP Limit: ∞');
    });
  });
});
