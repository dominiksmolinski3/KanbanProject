const connect = async () => {
  const { default: pg } = await import('pg');
  const client = new pg.Client({
    host: process.env.SEED_PGHOST || 'localhost',
    port: Number(process.env.SEED_PGPORT || 5432),
    database: process.env.SEED_PGDATABASE || 'kanban',
    user: process.env.SEED_PGUSER || 'kanban',
    password: process.env.SEED_PGPASSWORD || '',
  });
  await client.connect();
  return client;
};

const lastMailId = async (email) => {
  const client = await connect();
  try {
    const { rows } = await client.query('select coalesce(max(id), 0) as id from email_outbox where recipient = $1', [email]);
    return Number(rows[0].id);
  } finally {
    await client.end();
  }
};

const mailedCode = async ({ email, after = 0 }) => {
  const client = await connect();
  try {
    const deadline = Date.now() + 30000;
    while (Date.now() < deadline) {
      const { rows } = await client.query(
        "select substring(text_body from '\\d{6}') as code from email_outbox where recipient = $1 and id > $2 and text_body ~ '\\d{6}' order by id desc limit 1",
        [email, after],
      );
      if (rows.length > 0 && rows[0].code) return rows[0].code;
      await new Promise((resolve) => setTimeout(resolve, 500));
    }
    throw new Error(`No mail with a code was queued for ${email}`);
  } finally {
    await client.end();
  }
};

/** @type {Cypress.ConfigOptions} */
const config = {
  component: {
    devServer: {
      framework: "react",
      bundler: "vite",
    },
  },

  e2e: {
    baseUrl: 'http://localhost:5173',

    setupNodeEvents(on) {
      on('task', { mailedCode, lastMailId });
    },

    specPattern: 'cypress/e2e/**/*.cy.{js,jsx,ts,tsx}',

    experimentalCspAllowList: [
      'script-src',
      'script-src-elem',
      'default-src',
      'form-action',
      'child-src',
      'frame-src',
    ],
  },
};

export default config;
