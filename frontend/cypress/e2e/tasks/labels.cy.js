afterEach(() => {
  cy.resetBoard();
});

const openTask = (title) => {
  cy.contains('.task', title).click();
  cy.get('.add-label-button', { timeout: 15000 }).should('be.visible');
};

const addCustomLabel = (name, color) => {
  cy.get('.add-label-button').click();
  cy.contains('.custom-label-option', 'Add custom label').click();
  cy.get('.custom-label-form-portal input[type="text"]').type(name);
  if (color) {
    cy.get('.custom-label-form-portal input[type="color"]').then(($input) => {
      const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
      setter.call($input[0], color);
      $input[0].dispatchEvent(new Event('input', { bubbles: true }));
    });
  }
  cy.contains('.custom-label-form-portal button', 'Add').click();
};

const chip = (name) => cy.contains('.labels-container .label', name);

describe('Task labels', () => {
  beforeEach(() => {
    cy.openBoard({ columns: ['Backlog'], rows: ['Default Row'], tasks: ['Labelled Task', 'Other Task'] });
  });

  it('adds a custom label in a chosen colour and keeps it after the panel is reopened', () => {
    openTask('Labelled Task');
    addCustomLabel('Needs review', '#ff0000');

    chip('Needs review').should('be.visible')
      .find('.label-color-dot').should('have.css', 'background-color', 'rgb(255, 0, 0)');
    cy.get('.custom-label-form-portal').should('not.exist');

    cy.get('.close-panel-btn').click();
    openTask('Labelled Task');
    chip('Needs review').find('.label-color-dot').should('have.css', 'background-color', 'rgb(255, 0, 0)');
  });

  it('does not add the same label twice, whatever its case', () => {
    openTask('Labelled Task');
    addCustomLabel('Urgent');
    chip('Urgent').should('be.visible');

    addCustomLabel('URGENT');
    cy.contains('This label has already been added to the task').should('be.visible');
    cy.get('.labels-container .label').should('have.length', 1);
  });

  it('removes a label and offers a used label on another task', () => {
    openTask('Labelled Task');
    addCustomLabel('Shared label');
    chip('Shared label').should('be.visible');
    cy.get('.close-panel-btn').click();

    openTask('Other Task');
    cy.get('.add-label-button').click();
    cy.contains('.section-title', 'Existing labels').parent().contains('.label-option', 'Shared label').click();
    chip('Shared label').should('be.visible');

    chip('Shared label').find('.remove-label-button').click();
    cy.get('.labels-container .label').should('not.exist');

    cy.get('.close-panel-btn').click();
    openTask('Other Task');
    cy.get('.labels-container .label').should('not.exist');
    cy.get('.close-panel-btn').click();
    openTask('Labelled Task');
    chip('Shared label').should('be.visible');
  });

  it('ignores a blank name', () => {
    openTask('Labelled Task');
    cy.get('.add-label-button').click();
    cy.contains('.custom-label-option', 'Add custom label').click();
    cy.get('.custom-label-form-portal input[type="text"]').type('   ');
    cy.contains('.custom-label-form-portal button', 'Add').should('be.disabled');
    cy.get('.labels-container .label').should('not.exist');
  });
});
