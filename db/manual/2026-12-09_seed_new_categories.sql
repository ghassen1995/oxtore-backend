-- Client amendment 2026-12-08 (addendum §23): 8 new marketplace categories.
-- "Vêtements" and "Jouets" are distinct from the existing "mode" (Fashion) and "enfants" (Kids) slugs, per product
-- decision, so they are new rows (clothing, toys) rather than a rename of those.
-- Same convention as db/manual/2026-10-27_seed_categories.sql: safe to run more than once, existing slugs untouched.

INSERT INTO categories (slug, name, icon) VALUES
    ('art-gallery',         'Art Gallery',           'color-palette-outline'),
    ('flea-market',         'Flea Market',           'pricetags-outline'),
    ('collectibles',        'Collectibles',          'ribbon-outline'),
    ('clothing',             'Clothing',              'shirt-outline'),
    ('toys',                'Toys',                  'game-controller-outline'),
    ('jewelry-accessories', 'Jewelry & Accessories', 'diamond-outline'),
    ('office-supplies',     'Office Supplies',       'briefcase-outline'),
    ('books',               'Books',                 'book-outline')
ON CONFLICT (slug) DO NOTHING;
