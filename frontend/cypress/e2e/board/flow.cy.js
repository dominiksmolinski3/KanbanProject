afterEach(() => {
  cy.resetBoard();
});

const openFlow = (layout) => {
  cy.openBoard({ rows: ['Default Row'], ...layout });
  cy.get('a[href="/flow"]').first().click();
  cy.get('.flow-tile').should('have.length', 4);
};

const COLUMNS = ['Backlog', 'Doing', 'Done'];

describe('Flow metrics', () => {
  it('shows the four tiles and no finished cards on a board nothing has finished on', () => {
    openFlow({ columns: COLUMNS, tasks: ['Still open'] });

    cy.contains('.flow-tile', /finished/i).find('.flow-tile-value').should('have.text', '0');
  });

  it('draws the charts and names every column in the cumulative flow legend', () => {
    openFlow({ columns: COLUMNS, tasks: ['Still open'] });

    cy.get('.flow-card').should('have.length.at.least', 2);
    COLUMNS.forEach((name) => {
      cy.contains('.flow-legend li', name).should('exist');
    });
  });

  it('keeps the tiles when the window is narrowed', () => {
    openFlow({ columns: COLUMNS, tasks: ['Still open'] });

    cy.get('.flow-filters select').first().select('Last 14 days');

    cy.get('.flow-filters select').first().find('option:selected').should('have.text', 'Last 14 days');
    cy.get('.flow-tile').should('have.length', 4);
    cy.get('.flow-card').should('have.length.at.least', 2);
  });

  it('lets the owner save the finish line as a board definition and reset it', () => {
    openFlow({ columns: COLUMNS, tasks: ['Still open'] });

    cy.get('.flow-definition-save').should('not.exist');
    cy.get('.flow-definition-reset').should('not.exist');

    cy.get('.flow-filters select').last().select('Doing');
    cy.get('.flow-definition-save').click();

    cy.get('.flow-definition-reset').should('be.visible');
    cy.get('.flow-definition-save').should('not.exist');

    cy.get('.flow-definition-reset').click();
    cy.get('.flow-definition-reset').should('not.exist');
  });
});
