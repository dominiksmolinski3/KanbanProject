describe('Signed-in devices', () => {
  const signIn = () => cy.fixture('test-account').then((account) => {
    cy.visit('/');
    cy.get('input[type="email"]').first().type(account.email);
    cy.get('input[type="password"]').first().type(account.password, { log: false });
    cy.contains('button', 'Sign In').click();
    cy.url({ timeout: 20000 }).should('include', '/board');
  });

  it('lists this device and signs another one out only when the confirmation is accepted', () => {
    let accept = false;
    const asked = [];
    cy.on('window:confirm', (text) => {
      asked.push(text);
      return accept;
    });

    signIn();
    // A different user agent, so the server keeps it apart from the browser's own session.
    cy.fixture('test-account').then((account) => {
      cy.request({
        method: 'POST',
        url: '/api/auth/login',
        headers: { 'User-Agent': 'Cypress second device' },
        body: { email: account.email, password: account.password },
      }).its('body.sessionId').as('otherSession');
    });

    cy.visit('/sessions');
    cy.get('.device-item.device-current', { timeout: 15000 }).should('have.length', 1)
      .find('.device-badge').should('be.visible');

    cy.get('@otherSession').then((otherSession) => {
      const other = `.device-item[data-session-id="${otherSession}"]`;
      cy.get(other).should('not.have.class', 'device-current');

      cy.get(other).find('.device-end-btn').click();
      cy.then(() => expect(asked).to.deep.equal(['Sign this device out?']));
      cy.get(other).should('exist');

      cy.then(() => { accept = true; });
      cy.get(other).find('.device-end-btn').click();
      cy.contains('That session has been signed out', { timeout: 15000 }).should('be.visible');
      cy.get(other).should('not.exist');
    });

    cy.get('.device-item.device-current').should('have.length', 1);
    cy.url().should('include', '/sessions');
  });

  it('signs this browser out when its own session is ended', () => {
    cy.on('window:confirm', (text) => {
      expect(text).to.contain('This is the device you are using');
      return true;
    });

    signIn();
    cy.visit('/sessions');
    cy.get('.device-item.device-current .device-end-btn', { timeout: 15000 }).click();

    cy.get('input[type="email"]', { timeout: 10000 }).should('be.visible');
    cy.window().its('localStorage.token').should('not.exist');
  });
});
