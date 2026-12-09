import React from 'react';
import { render, screen, within } from '@testing-library/react';
import OnboardingBusinessPage from '../app/onboarding/business/page';

jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: jest.fn(), replace: jest.fn(), back: jest.fn() }),
}));

describe('Merchant Onboarding Business Details — State & UT Selector', () => {
  test('renders all 28 Indian States and 8 Union Territories', () => {
    render(<OnboardingBusinessPage />);

    const select = screen.getByLabelText(/State \/ Union Territory/i) as HTMLSelectElement;
    expect(select).toBeInTheDocument();

    const optgroups = Array.from(select.querySelectorAll('optgroup'));
    expect(optgroups).toHaveLength(2);
    expect(optgroups[0]).toHaveAttribute('label', 'States (28)');
    expect(optgroups[1]).toHaveAttribute('label', 'Union Territories (8)');

    const stateOptions = Array.from(optgroups[0].querySelectorAll('option'));
    const utOptions = Array.from(optgroups[1].querySelectorAll('option'));

    expect(stateOptions).toHaveLength(28);
    expect(utOptions).toHaveLength(8);

    // Total options = 1 placeholder + 28 states + 8 union territories
    expect(within(select).getAllByRole('option')).toHaveLength(37);

    // Spot check states & all 8 UTs
    expect(screen.getByRole('option', { name: 'Andhra Pradesh' })).toHaveValue('AP');
    expect(screen.getByRole('option', { name: 'Telangana' })).toHaveValue('TS');
    expect(screen.getByRole('option', { name: 'West Bengal' })).toHaveValue('WB');
    expect(screen.getByRole('option', { name: 'Andaman and Nicobar Islands' })).toHaveValue('AN');
    expect(screen.getByRole('option', { name: 'Chandigarh' })).toHaveValue('CH');
    expect(screen.getByRole('option', { name: 'Dadra and Nagar Haveli and Daman and Diu' })).toHaveValue('DN');
    expect(screen.getByRole('option', { name: 'Delhi' })).toHaveValue('DL');
    expect(screen.getByRole('option', { name: 'Jammu and Kashmir' })).toHaveValue('JK');
    expect(screen.getByRole('option', { name: 'Ladakh' })).toHaveValue('LA');
    expect(screen.getByRole('option', { name: 'Lakshadweep' })).toHaveValue('LD');
    expect(screen.getByRole('option', { name: 'Puducherry' })).toHaveValue('PY');
  });
});
