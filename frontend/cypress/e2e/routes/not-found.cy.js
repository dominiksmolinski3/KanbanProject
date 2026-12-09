describe('An address that does not exist', () => {
  it('says so and leads back home', () => {
    cy.readFile('public/locales/en/translation.json').then((en) => {
      cy.visit('/no/such/page');
      cy.contains('h1', en.notFound.title).should('be.visible');
      cy.contains(en.notFound.message).should('be.visible');
      cy.contains('a', en.notFound.backHome).click();
      cy.location('pathname').should('eq', '/');
    });
  });
});
